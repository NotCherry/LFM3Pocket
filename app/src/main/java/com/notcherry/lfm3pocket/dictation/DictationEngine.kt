package com.notcherry.lfm3pocket.dictation

import android.content.Context
import com.notcherry.lfm3pocket.CactusWhistleBridge
import com.notcherry.lfm3pocket.CactusWhistleModelDownloader
import com.notcherry.lfm3pocket.CactusWhistleSttProvider
import com.notcherry.lfm3pocket.RuntimePreferences
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.SttResult
import com.notcherry.lfm3pocket.TsttBridge
import com.notcherry.lfm3pocket.TsttModelDownloader
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.TsttSttProvider
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pluggable offline transcription + diarization engine contract (ADR 0062).
 *
 * Phase 1 ships [WavWaveformAndSegmentEngine] for offline 16 kHz WAV waveform extraction
 * and speech-region segmentation (audio-only mode). A future neural pack (Parakeet TDT 0.6B v3
 * + Silero VAD v5 + pyannote-3.0 + CAM++) plugs directly into this interface.
 */
interface DictationTranscriptionEngine {
    val isAudioOnly: Boolean

    fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): Result

    data class Result(
        val turns: List<AlignedTurn>,
        val speakerNames: Map<String, String>,
        val centroids: Map<String, FloatArray>,
        val languageHint: String,
    )
}

object WavWaveformAndSegmentEngine : DictationTranscriptionEngine {
    override val isAudioOnly: Boolean = true

    /**
     * Downsamples a 16 kHz mono PCM16 WAV file into [barCount] normalized amplitude bars
     * for rendering the touch-scrubbable waveform without loading the whole file into RAM.
     */
    fun extractWaveformBars(wavFile: File, barCount: Int = 72): FloatArray {
        if (!wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES || barCount <= 0) {
            return FloatArray(barCount.coerceAtLeast(1)) { 0.12f }
        }
        val pcmBytes = wavFile.length() - DictationAudioRecorder.HEADER_BYTES
        val totalSamples = pcmBytes / 2L
        if (totalSamples <= 0L) return FloatArray(barCount) { 0.12f }

        val samplesPerBar = maxOf(1L, totalSamples / barCount)
        val bars = FloatArray(barCount)
        val buf = ByteArray(4096)
        RandomAccessFile(wavFile, "r").use { raf ->
            for (b in 0 until barCount) {
                val targetBytes = minOf(samplesPerBar * 2L, 4096L).toInt()
                val startByte = DictationAudioRecorder.HEADER_BYTES + (b.toLong() * samplesPerBar * 2L)
                if (startByte >= wavFile.length()) {
                    bars[b] = 0.08f
                    continue
                }
                raf.seek(startByte)
                val read = raf.read(buf, 0, targetBytes)
                if (read < 2) {
                    bars[b] = 0.08f
                    continue
                }
                var sumSq = 0.0
                val n = read / 2
                for (i in 0 until n) {
                    val sample = (buf[i * 2].toInt() and 0xFF) or (buf[i * 2 + 1].toInt() shl 8)
                    sumSq += (sample * sample).toDouble()
                }
                val rms = sqrt(sumSq / n).toFloat() / 32768f
                bars[b] = (rms * 5.0f).coerceIn(0.08f, 1.0f)
            }
        }
        return bars
    }

    override fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): DictationTranscriptionEngine.Result {
        val pcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) {
            return DictationTranscriptionEngine.Result(
                turns = emptyList(),
                speakerNames = emptyMap(),
                centroids = emptyMap(),
                languageHint = "audio",
            )
        }

        val segments = detectSpeechWindows(wavFile)
        val effectiveSegments = if (segments.isEmpty()) {
            listOf(0L to durationMs)
        } else {
            segments
        }

        val turns = effectiveSegments.mapIndexed { idx, (startMs, endMs) ->
            AlignedTurn(
                speakerId = "speaker_1",
                startMs = startMs,
                endMs = endMs.coerceAtLeast(startMs),
                text = segmentLabelFormatter(idx + 1),
                isProvisional = true,
            )
        }
        return DictationTranscriptionEngine.Result(
            turns = turns,
            speakerNames = mapOf("speaker_1" to defaultSpeakerName),
            centroids = emptyMap(),
            languageHint = "audio",
        )
    }

    internal fun detectSpeechWindows(wavFile: File): List<Pair<Long, Long>> {
        val frameSamples = 512 // 32 ms @ 16 kHz
        val frameBytes = ByteArray(frameSamples * 2)
        val windows = ArrayList<Pair<Long, Long>>()
        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechMs = 0L
        var frameIdx = 0L

        RandomAccessFile(wavFile, "r").use { raf ->
            if (raf.length() <= DictationAudioRecorder.HEADER_BYTES) return emptyList()
            raf.seek(DictationAudioRecorder.HEADER_BYTES.toLong())
            while (true) {
                val read = raf.read(frameBytes)
                if (read < 2) break
                val samples = read / 2
                var peak = 0
                for (i in 0 until samples) {
                    val s = (frameBytes[i * 2].toInt() and 0xFF) or (frameBytes[i * 2 + 1].toInt() shl 8)
                    val a = abs(s)
                    if (a > peak) peak = a
                }
                val nowMs = (frameIdx * frameSamples * 1000L) / DictationAudioRecorder.SAMPLE_RATE
                val loud = peak >= 700
                if (loud) {
                    if (!inSpeech) {
                        inSpeech = true
                        speechStartMs = nowMs
                    }
                    lastSpeechMs = nowMs + 32L
                } else if (inSpeech && (nowMs - lastSpeechMs) >= 650L) {
                    if (lastSpeechMs - speechStartMs >= 250L) {
                        windows.add(speechStartMs to lastSpeechMs)
                    }
                    inSpeech = false
                }
                frameIdx++
            }
        }
        if (inSpeech && lastSpeechMs - speechStartMs >= 250L) {
            windows.add(speechStartMs to lastSpeechMs)
        }
        return windows
    }

    /**
     * Splits any speech window longer than [maxWindowMs] into contiguous chunks so on-device
     * STT buffers stay bounded on long monologues.
     */
    internal fun splitLongWindows(
        windows: List<Pair<Long, Long>>,
        maxWindowMs: Long = 28_000L,
    ): List<Pair<Long, Long>> {
        if (maxWindowMs <= 0L) return windows
        val out = ArrayList<Pair<Long, Long>>(windows.size)
        for ((startMs, endMs) in windows) {
            if (endMs <= startMs) continue
            var cursor = startMs
            while (cursor < endMs) {
                val chunkEnd = minOf(endMs, cursor + maxWindowMs)
                out.add(cursor to chunkEnd)
                cursor = chunkEnd
            }
        }
        return out
    }

    /**
     * Reads a [startMs, endMs] slice of a 16 kHz mono PCM16 WAV file as normalized floats in [-1, 1]
     * without loading the full recording into memory.
     */
    internal fun readPcm16RangeAsFloat(
        wavFile: File,
        startMs: Long,
        endMs: Long,
    ): FloatArray {
        if (!wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES || endMs <= startMs) {
            return FloatArray(0)
        }
        val totalPcmBytes = wavFile.length() - DictationAudioRecorder.HEADER_BYTES
        val totalSamples = totalPcmBytes / 2L
        val startSample = ((startMs.coerceAtLeast(0L) * DictationAudioRecorder.SAMPLE_RATE) / 1000L)
            .coerceIn(0L, totalSamples)
        val endSample = ((endMs.coerceAtLeast(startMs) * DictationAudioRecorder.SAMPLE_RATE) / 1000L)
            .coerceIn(startSample, totalSamples)
        val count = (endSample - startSample).toInt()
        if (count <= 0) return FloatArray(0)

        val byteBuf = ByteArray(count * 2)
        RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(DictationAudioRecorder.HEADER_BYTES + startSample * 2L)
            var offset = 0
            while (offset < byteBuf.size) {
                val read = raf.read(byteBuf, offset, byteBuf.size - offset)
                if (read <= 0) break
                offset += read
            }
            val actualSamples = offset / 2
            val out = FloatArray(actualSamples)
            for (i in 0 until actualSamples) {
                val s = ((byteBuf[i * 2].toInt() and 0xFF) or (byteBuf[i * 2 + 1].toInt() shl 8)).toShort()
                out[i] = (s / 32768f).coerceIn(-1f, 1f)
            }
            return out
        }
    }
}

data class DictationAsrStatus(
    val selectedMode: SpeechInputMode = SpeechInputMode.OMNI_AUDIO,
    val activeBackend: SpeechInputMode? = null,
    val tsttReady: Boolean = false,
    val whistleReady: Boolean = false,
    val tsttVariant: TsttModelManifest.Variant = TsttModelManifest.Variant.TINY,
    val tsttDownloading: Boolean = false,
    val whistleDownloading: Boolean = false,
    val downloadProgressText: String? = null,
) {
    val hasReadyBackend: Boolean get() = activeBackend != null
}

/**
 * Offline transcription engine for Dictation Studio that reuses Hanami's installed on-device
 * STT providers (`tstt` Tiny/Parakeet-110M or Cactus Whistle) over detected speech segments,
 * falling back cleanly to [WavWaveformAndSegmentEngine] when no ASR model is installed.
 */
class OfflineSttDictationEngine(
    private val context: Context,
    private val cancelled: AtomicBoolean = AtomicBoolean(false),
) : DictationTranscriptionEngine {

    companion object {
        fun inspectStatus(context: Context, downloadProgressText: String? = null): DictationAsrStatus {
            val prefs = RuntimePreferences(context)
            val selected = prefs.speechInputMode()
            val tsttReady = TsttSttProvider().availability(context).available
            val whistleReady = CactusWhistleSttProvider().availability(context).available
            val active = when {
                selected == SpeechInputMode.TSTT_STT && tsttReady -> SpeechInputMode.TSTT_STT
                selected == SpeechInputMode.CACTUS_WHISTLE_STT && whistleReady -> SpeechInputMode.CACTUS_WHISTLE_STT
                tsttReady -> SpeechInputMode.TSTT_STT
                whistleReady -> SpeechInputMode.CACTUS_WHISTLE_STT
                else -> null
            }
            return DictationAsrStatus(
                selectedMode = selected,
                activeBackend = active,
                tsttReady = tsttReady,
                whistleReady = whistleReady,
                tsttVariant = prefs.tsttModelVariant(),
                tsttDownloading = TsttModelDownloader.isDownloading(),
                whistleDownloading = CactusWhistleModelDownloader.isDownloading(),
                downloadProgressText = downloadProgressText,
            )
        }
    }

    override val isAudioOnly: Boolean
        get() = !inspectStatus(context).hasReadyBackend

    override fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): DictationTranscriptionEngine.Result {
        val status = inspectStatus(context)
        val backend = status.activeBackend
            ?: return WavWaveformAndSegmentEngine.transcribeAndDiarize(
                wavFile = wavFile,
                enrolledProfiles = enrolledProfiles,
                defaultSpeakerName = defaultSpeakerName,
                segmentLabelFormatter = segmentLabelFormatter,
            )

        val pcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) {
            return DictationTranscriptionEngine.Result(
                turns = emptyList(),
                speakerNames = emptyMap(),
                centroids = emptyMap(),
                languageHint = "audio",
            )
        }

        val prefs = RuntimePreferences(context)
        val modelPath = when (backend) {
            SpeechInputMode.TSTT_STT -> prefs.tsttModelPath()
            SpeechInputMode.CACTUS_WHISTLE_STT -> prefs.cactusWhistleModelPath()
            else -> ""
        }
        val rawWindows = WavWaveformAndSegmentEngine.detectSpeechWindows(wavFile)
            .ifEmpty { listOf(0L to durationMs) }
        val windows = WavWaveformAndSegmentEngine.splitLongWindows(rawWindows)

        val transcribedTurns = ArrayList<AlignedTurn>(windows.size)
        for ((startMs, endMs) in windows) {
            if (cancelled.get()) break
            val pcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, startMs, endMs)
            if (pcm.isEmpty()) continue
            val stt: SttResult = when (backend) {
                SpeechInputMode.TSTT_STT -> TsttBridge.transcribe(modelPath, pcm, cancelled)
                SpeechInputMode.CACTUS_WHISTLE_STT -> CactusWhistleBridge.transcribe(modelPath, pcm, cancelled)
                else -> SttResult.unavailable("No offline STT backend")
            }
            if (stt.status == SttResult.Status.CANCELLED) break
            val text = stt.text?.trim().orEmpty()
            if (stt.status == SttResult.Status.OK && text.isNotEmpty()) {
                transcribedTurns.add(
                    AlignedTurn(
                        speakerId = "speaker_1",
                        startMs = startMs,
                        endMs = endMs.coerceAtLeast(startMs),
                        text = text,
                        isProvisional = false,
                    ),
                )
            }
        }

        if (transcribedTurns.isEmpty()) {
            return WavWaveformAndSegmentEngine.transcribeAndDiarize(
                wavFile = wavFile,
                enrolledProfiles = enrolledProfiles,
                defaultSpeakerName = defaultSpeakerName,
                segmentLabelFormatter = segmentLabelFormatter,
            )
        }

        val lang = if (backend == SpeechInputMode.TSTT_STT) "en" else "auto"
        return DictationTranscriptionEngine.Result(
            turns = transcribedTurns,
            speakerNames = mapOf("speaker_1" to defaultSpeakerName),
            centroids = emptyMap(),
            languageHint = lang,
        )
    }
}
