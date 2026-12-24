package com.notcherry.lfm3pocket.dictation

import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.TsttModelManifest
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pluggable offline transcription + diarization engine contract (ADR 0062).
 *
 * Phase 1 ships [WavWaveformAndSegmentEngine] for offline 16 kHz WAV waveform extraction
 * and speech-region segmentation (audio-only mode). Phase 2 pairs [OfflineSttDictationEngine]
 * with [NeuralSpeakerDiarizer] (`pyannote-segmentation-3.0` + `3D-Speaker CAM++`, ADR 0066)
 * and [TranscriptAligner] for on-device multi-speaker attribution and biometric voiceprints.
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
        val matchedProfiles: Map<String, String> = emptyMap(),
        val diarizationWarning: String? = null,
        val diarizationOutcome: DiarizationOutcome? = null,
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

enum class DictationAsrChoice(val wireName: String) {
    AUTO("auto"),
    PARAKEET_V3("parakeet_v3"),
    NEMOTRON_LIVE("nemotron_live"),
    TSTT("tstt"),
    WHISTLE("whistle");

    companion object {
        fun fromWire(raw: String?): DictationAsrChoice =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class VoiceModelRole {
    LIVE_ASR,
    OFFLINE_ASR,
    LIVE_DIAR,
    OFFLINE_DIAR,
}

data class SpeechResolution(
    val requestedPackId: String,
    val resolvedPackId: String?,
    val role: VoiceModelRole,
    val isFallback: Boolean,
    val reasonCode: String,
    val detail: String,
)

sealed interface DiarizationOutcome {
    data class Success(
        val result: NeuralSpeakerDiarizer.DiarizationResult,
        val elapsedMs: Long,
    ) : DiarizationOutcome

    data class NoSpeakersDetected(
        val reason: String,
        val durationMs: Long,
        val activeSpeechMs: Long,
    ) : DiarizationOutcome

    data class SkippedLowMemory(
        val availMb: Long,
        val requiredMb: Long,
    ) : DiarizationOutcome

    data class SkippedNotInstalled(val packId: String) : DiarizationOutcome

    data class Failed(
        val stage: String,
        val errorCode: String,
        val message: String,
    ) : DiarizationOutcome
}

data class DictationAsrStatus(
    val selectedChoice: DictationAsrChoice = DictationAsrChoice.AUTO,
    val activeBackend: SpeechInputMode? = null,
    val parakeetV3Ready: Boolean = false,
    val parakeetV3Active: Boolean = false,
    val parakeetV3Downloading: Boolean = false,
    val nemotronOfflineFallbackActive: Boolean = false,
    val offlineResolution: SpeechResolution? = null,
    val liveResolution: SpeechResolution? = null,
    val diarizationReady: Boolean = false,
    val diarizationDownloading: Boolean = false,
    val nemotronLiveAsrReady: Boolean = false,
    val nemotronLiveAsrDownloading: Boolean = false,
    val nemotronLiveDiarReady: Boolean = false,
    val nemotronLiveDiarDownloading: Boolean = false,
    val tsttReady: Boolean = false,
    val tsttTinyReady: Boolean = false,
    val tsttAccurateReady: Boolean = false,
    val whistleReady: Boolean = false,
    val activeTsttVariant: TsttModelManifest.Variant? = null,
    val tsttDownloading: Boolean = false,
    val downloadingTsttVariant: TsttModelManifest.Variant? = null,
    val whistleDownloading: Boolean = false,
    val downloadProgressText: String? = null,
) {
    val hasLiveAsrBackend: Boolean get() = nemotronLiveAsrReady
    val hasOfflineAsrBackend: Boolean
        get() = parakeetV3Active || nemotronOfflineFallbackActive || activeBackend != null
    val hasAnyAsrBackend: Boolean get() = hasLiveAsrBackend || hasOfflineAsrBackend
    val hasReadyBackend: Boolean get() = hasAnyAsrBackend
}

enum class TranscribeStage {
    DIARIZING,
    TRANSCRIBING,
}

sealed interface OfflineTranscribeOutcome {
    data class Success(val result: DictationTranscriptionEngine.Result) : OfflineTranscribeOutcome
    data object NoSpeech : OfflineTranscribeOutcome
    data object Cancelled : OfflineTranscribeOutcome
    data class Error(val message: String) : OfflineTranscribeOutcome
    data class Unavailable(val message: String) : OfflineTranscribeOutcome
}
