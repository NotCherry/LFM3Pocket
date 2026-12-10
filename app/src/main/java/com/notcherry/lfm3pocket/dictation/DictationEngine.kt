package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.util.Log
import com.notcherry.lfm3pocket.CactusWhistleBridge
import com.notcherry.lfm3pocket.CactusWhistleModelDownloader
import com.notcherry.lfm3pocket.CactusWhistleSttProvider
import com.notcherry.lfm3pocket.NemotronStreamingAsrDownloadTask
import com.notcherry.lfm3pocket.NemotronStreamingDiarizerDownloadTask
import com.notcherry.lfm3pocket.ParakeetTdtV3DownloadTask
import com.notcherry.lfm3pocket.RuntimePreferences
import com.notcherry.lfm3pocket.SpeakerDiarizationDownloadTask
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.SttResult
import com.notcherry.lfm3pocket.TsttBridge
import com.notcherry.lfm3pocket.TsttModelDownloader
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.TsttModelStore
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
    TSTT("tstt"),
    WHISTLE("whistle");

    companion object {
        fun fromWire(raw: String?): DictationAsrChoice =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

data class DictationAsrStatus(
    val selectedChoice: DictationAsrChoice = DictationAsrChoice.AUTO,
    val activeBackend: SpeechInputMode? = null,
    val parakeetV3Ready: Boolean = false,
    val parakeetV3Active: Boolean = false,
    val parakeetV3Downloading: Boolean = false,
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
    val hasReadyBackend: Boolean get() = parakeetV3Active || activeBackend != null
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

/**
 * Offline transcription & neural diarization engine for Dictation Studio supporting:
 * - Optional neural speaker diarization (`pyannote-segmentation-3.0` + `3D-Speaker CAM++`, ADR 0066)
 * - NVIDIA Parakeet TDT 0.6B v3 INT8 via ONNX Runtime with word-level timestamps (ADR 0065)
 * - Hanami's pinned English STT backends (`tstt` Tiny/Parakeet-110M and Cactus Whistle; ADR 0063)
 * without mutating Chat's global `speech_input_mode`.
 */
class OfflineSttDictationEngine(
    private val context: Context,
    private val cancelled: AtomicBoolean = AtomicBoolean(false),
) : DictationTranscriptionEngine {

    companion object {
        private const val PREFS_NAME = "dictation_prefs"
        private const val KEY_ASR_CHOICE = "dictation_asr_choice"

        fun readChoice(context: Context): DictationAsrChoice {
            val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ASR_CHOICE, DictationAsrChoice.AUTO.wireName)
            return DictationAsrChoice.fromWire(raw)
        }

        fun writeChoice(context: Context, choice: DictationAsrChoice) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ASR_CHOICE, choice.wireName)
                .apply()
        }

        /**
         * Maps a newly transcribed time window onto the best-overlapping existing turn's speaker
         * so re-transcribing a multi-speaker session without diarization preserves assignments.
         */
        internal fun alignSpeakerForWindow(
            startMs: Long,
            endMs: Long,
            existingTurns: List<AlignedTurn>,
            defaultSpeakerId: String = "speaker_1",
        ): String {
            if (existingTurns.isEmpty() || endMs <= startMs) return defaultSpeakerId
            var bestSpeaker = defaultSpeakerId
            var bestOverlap = 0L
            for (turn in existingTurns) {
                val overlap = minOf(endMs, turn.endMs) - maxOf(startMs, turn.startMs)
                if (overlap > bestOverlap) {
                    bestOverlap = overlap
                    bestSpeaker = turn.speakerId
                }
            }
            return bestSpeaker
        }

        internal data class ResolvedAsrBackend(
            val parakeetV3Active: Boolean,
            val speechBackend: SpeechInputMode?,
        )

        internal fun resolveActiveBackend(
            choice: DictationAsrChoice,
            parakeetV3Ready: Boolean,
            tsttReady: Boolean,
            whistleReady: Boolean,
        ): ResolvedAsrBackend = when (choice) {
            DictationAsrChoice.PARAKEET_V3 -> when {
                parakeetV3Ready -> ResolvedAsrBackend(true, null)
                tsttReady -> ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT)
                whistleReady -> ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT)
                else -> ResolvedAsrBackend(false, null)
            }
            DictationAsrChoice.TSTT -> when {
                tsttReady -> ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT)
                parakeetV3Ready -> ResolvedAsrBackend(true, null)
                whistleReady -> ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT)
                else -> ResolvedAsrBackend(false, null)
            }
            DictationAsrChoice.WHISTLE -> when {
                whistleReady -> ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT)
                parakeetV3Ready -> ResolvedAsrBackend(true, null)
                tsttReady -> ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT)
                else -> ResolvedAsrBackend(false, null)
            }
            DictationAsrChoice.AUTO -> when {
                parakeetV3Ready -> ResolvedAsrBackend(true, null)
                tsttReady -> ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT)
                whistleReady -> ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT)
                else -> ResolvedAsrBackend(false, null)
            }
        }

        fun inspectStatus(
            context: Context,
            downloadProgressText: String? = null,
            downloadingTsttVariant: TsttModelManifest.Variant? = null,
        ): DictationAsrStatus {
            val choice = readChoice(context)
            val parakeetV3Ready = ParakeetTdtV3Store(context).isReady()
            val diarizationReady = SpeakerDiarizationStore(context).isReady()
            val nemotronLiveAsrReady = VerifiedOnnxPackStore.forNemotronStreamingAsr(context).isReady()
            val nemotronLiveDiarReady = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context).isReady()
            val store = TsttModelStore(context)
            val tsttTinyReady = store.isReady(TsttModelManifest.Variant.TINY)
            val tsttAccurateReady = store.isReady(TsttModelManifest.Variant.ACCURATE)
            val tsttReady = TsttSttProvider().availability(context).available
            val whistleReady = CactusWhistleSttProvider().availability(context).available
            val activeTsttVariant = when {
                tsttAccurateReady -> TsttModelManifest.Variant.ACCURATE
                tsttTinyReady -> TsttModelManifest.Variant.TINY
                else -> null
            }

            val resolved = resolveActiveBackend(
                choice = choice,
                parakeetV3Ready = parakeetV3Ready,
                tsttReady = tsttReady,
                whistleReady = whistleReady,
            )
            val tsttDownloading = TsttModelDownloader.isDownloading()
            return DictationAsrStatus(
                selectedChoice = choice,
                activeBackend = resolved.speechBackend,
                parakeetV3Ready = parakeetV3Ready,
                parakeetV3Active = resolved.parakeetV3Active,
                parakeetV3Downloading = ParakeetTdtV3DownloadTask.isDownloading(),
                diarizationReady = diarizationReady,
                diarizationDownloading = SpeakerDiarizationDownloadTask.isDownloading(),
                nemotronLiveAsrReady = nemotronLiveAsrReady,
                nemotronLiveAsrDownloading = NemotronStreamingAsrDownloadTask.isDownloading(),
                nemotronLiveDiarReady = nemotronLiveDiarReady,
                nemotronLiveDiarDownloading = NemotronStreamingDiarizerDownloadTask.isDownloading(),
                tsttReady = tsttReady,
                tsttTinyReady = tsttTinyReady,
                tsttAccurateReady = tsttAccurateReady,
                whistleReady = whistleReady,
                activeTsttVariant = activeTsttVariant,
                tsttDownloading = tsttDownloading,
                downloadingTsttVariant = if (tsttDownloading) {
                    downloadingTsttVariant ?: RuntimePreferences(context).tsttModelVariant()
                } else {
                    null
                },
                whistleDownloading = CactusWhistleModelDownloader.isDownloading(),
                downloadProgressText = downloadProgressText,
            )
        }

        internal fun buildSpeakerNames(
            turns: List<AlignedTurn>,
            matchedProfiles: Map<String, EnrolledVoiceprint>,
            defaultSpeakerName: String,
            speakerNameFormatter: ((Int) -> String)?,
        ): Map<String, String> {
            val ids = LinkedHashSet<String>()
            turns.forEach {
                ids.add(it.speakerId)
                if (it.overlapSpeakerId != null) ids.add(it.overlapSpeakerId)
            }
            if (ids.isEmpty()) return mapOf("speaker_1" to defaultSpeakerName)
            val names = LinkedHashMap<String, String>()
            ids.forEachIndexed { idx, spkId ->
                val matched = matchedProfiles[spkId]?.displayName?.takeIf { it.isNotBlank() }
                names[spkId] = matched
                    ?: speakerNameFormatter?.invoke(idx + 1)
                    ?: if (idx == 0) defaultSpeakerName else "Speaker ${idx + 1}"
            }
            return names
        }

        internal fun resolveUnknownSpeakers(
            turns: List<AlignedTurn>,
            diarizationSegments: List<DiarizationSegment>,
        ): List<AlignedTurn> {
            if (diarizationSegments.isEmpty()) return turns
            return turns.map { turn ->
                if (turn.speakerId != TranscriptAligner.UNKNOWN_SPEAKER_ID) {
                    turn
                } else {
                    val mid = (turn.startMs + turn.endMs) / 2L
                    val nearest = diarizationSegments.minByOrNull { seg ->
                        when {
                            mid < seg.startMs -> seg.startMs - mid
                            mid > seg.endMs -> mid - seg.endMs
                            else -> 0L
                        }
                    }?.speakerId ?: "speaker_1"
                    turn.copy(speakerId = nearest)
                }
            }
        }
    }

    override val isAudioOnly: Boolean
        get() = !inspectStatus(context).hasReadyBackend

    fun transcribeOffline(
        wavFile: File,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn> = emptyList(),
        enrolledProfiles: List<EnrolledVoiceprint> = emptyList(),
        speakerNameFormatter: ((Int) -> String)? = null,
        onStageChanged: ((TranscribeStage) -> Unit)? = null,
    ): OfflineTranscribeOutcome {
        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
        val status = inspectStatus(context)
        if (!status.hasReadyBackend) {
            return OfflineTranscribeOutcome.Unavailable("No offline ASR model installed")
        }

        val pcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) return OfflineTranscribeOutcome.NoSpeech

        val maxChunkMs = if (status.parakeetV3Active) 24_000L else 28_000L

        // Phase 1: Neural Speaker Diarization (pyannote-segmentation-3.0 + 3D-Speaker CAM++).
        // Runs and closes all diarization ONNX sessions BEFORE opening ~800 MB Parakeet TDT v3.
        var diarization: NeuralSpeakerDiarizer.DiarizationResult? = null
        var diarizationWarning: String? = null
        val diarizationStore = SpeakerDiarizationStore(context)
        if (diarizationStore.isReady()) {
            onStageChanged?.invoke(TranscribeStage.DIARIZING)
            try {
                val res = NeuralSpeakerDiarizer.diarize(
                    wavFile = wavFile,
                    store = diarizationStore,
                    enrolledProfiles = enrolledProfiles,
                    cancelled = cancelled,
                    context = context,
                    maxAsrChunkMs = maxChunkMs,
                )
                if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                if (res.segments.isNotEmpty()) {
                    diarization = res
                }
            } catch (oom: OutOfMemoryError) {
                if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                Log.w("OfflineSttDictation", "Neural diarization ran out of memory; falling back to single-speaker mode", oom)
                diarization = null
                diarizationWarning = "OutOfMemoryError"
            } catch (e: Exception) {
                if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                Log.w("OfflineSttDictation", "Neural diarization failed; falling back to single-speaker mode", e)
                diarization = null
                diarizationWarning = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            }
        }

        onStageChanged?.invoke(TranscribeStage.TRANSCRIBING)

        val vadWindows = DictationAudioPreprocessor.detectSpeechWindowsAdaptive(wavFile)
        val windows = if (diarization != null) {
            // Union pyannote regions with energy-VAD windows so quiet/short speech is never dropped.
            NeuralSpeakerDiarizer.mergeSpeechRegions(
                pyannoteRegions = diarization.speechRegions,
                vadRegions = vadWindows,
                totalDurationMs = durationMs,
                maxChunkMs = maxChunkMs,
            ).ifEmpty { listOf(0L to durationMs) }
        } else {
            val rawWindows = vadWindows.ifEmpty { listOf(0L to durationMs) }
            WavWaveformAndSegmentEngine.splitLongWindows(rawWindows, maxChunkMs)
        }

        if (status.parakeetV3Active) {
            return transcribeWithParakeetV3(
                wavFile = wavFile,
                windows = windows,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
            )
        }

        val backend = status.activeBackend
            ?: return OfflineTranscribeOutcome.Unavailable("No offline ASR model installed")
        val prefs = RuntimePreferences(context)
        val modelPath = when (backend) {
            SpeechInputMode.TSTT_STT -> prefs.tsttModelPath()
            SpeechInputMode.CACTUS_WHISTLE_STT -> prefs.cactusWhistleModelPath()
            else -> ""
        }

        val speakerWindows: List<Pair<Pair<Long, Long>, String?>> = if (diarization != null) {
            NeuralSpeakerDiarizer.buildSpeakerPureAsrWindows(
                segments = diarization.segments,
                totalDurationMs = durationMs,
                maxChunkMs = maxChunkMs,
            ).map { (it.startMs to it.endMs) to it.speakerId }
        } else {
            windows.map { it to null }
        }

        val transcribedTurns = ArrayList<AlignedTurn>(speakerWindows.size)
        var lastError: String? = null
        for ((window, diarizedSpeaker) in speakerWindows) {
            val (startMs, endMs) = window
            if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
            val rawPcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, startMs, endMs)
            if (rawPcm.isEmpty()) continue
            val pcm = DictationAudioPreprocessor.preprocessForInference(rawPcm)
            val stt: SttResult = when (backend) {
                SpeechInputMode.TSTT_STT -> TsttBridge.transcribe(modelPath, pcm, cancelled)
                SpeechInputMode.CACTUS_WHISTLE_STT -> CactusWhistleBridge.transcribe(modelPath, pcm, cancelled)
                else -> SttResult.unavailable("No offline STT backend")
            }
            if (cancelled.get() || stt.status == SttResult.Status.CANCELLED) {
                return OfflineTranscribeOutcome.Cancelled
            }
            when (stt.status) {
                SttResult.Status.OK -> {
                    val text = stt.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        val speakerId = diarizedSpeaker
                            ?: alignSpeakerForWindow(startMs, endMs, existingTurns)
                        transcribedTurns.add(
                            AlignedTurn(
                                speakerId = speakerId,
                                startMs = startMs,
                                endMs = endMs.coerceAtLeast(startMs),
                                text = text,
                                isProvisional = false,
                            ),
                        )
                    }
                }
                SttResult.Status.ERROR, SttResult.Status.UNAVAILABLE -> {
                    lastError = stt.message?.takeIf { it.isNotBlank() } ?: "Offline ASR error"
                }
                SttResult.Status.EMPTY, SttResult.Status.CANCELLED -> Unit
            }
        }

        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
        if (transcribedTurns.isEmpty()) {
            return if (lastError != null) {
                OfflineTranscribeOutcome.Error(lastError)
            } else {
                OfflineTranscribeOutcome.NoSpeech
            }
        }

        val speakerNames = buildSpeakerNames(
            turns = transcribedTurns,
            matchedProfiles = diarization?.matchedProfiles ?: emptyMap(),
            defaultSpeakerName = defaultSpeakerName,
            speakerNameFormatter = speakerNameFormatter,
        )

        // Both tstt and Cactus Whistle are English-only per ADR 0021 §5 / ADR 0060 / ADR 0063.
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = speakerNames,
                centroids = diarization?.centroids ?: emptyMap(),
                languageHint = "en",
                matchedProfiles = diarization?.matchedProfiles?.mapValues { it.value.profileId } ?: emptyMap(),
                diarizationWarning = diarizationWarning,
            ),
        )
    }

    private fun transcribeWithParakeetV3(
        wavFile: File,
        windows: List<Pair<Long, Long>>,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn>,
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        speakerNameFormatter: ((Int) -> String)?,
        diarizationWarning: String?,
    ): OfflineTranscribeOutcome {
        val store = ParakeetTdtV3Store(context)
        if (!store.isReady()) {
            return OfflineTranscribeOutcome.Unavailable("Parakeet TDT v3 model pack is not installed")
        }
        val transcribedTurns = ArrayList<AlignedTurn>(windows.size)
        val allTimedWords = ArrayList<TimedWord>()
        try {
            ParakeetTdtOnnxEngine.open(context, store).use { engine ->
                for ((startMs, endMs) in windows) {
                    if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                    val rawPcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, startMs, endMs)
                    if (rawPcm.isEmpty()) continue
                    val pcm = DictationAudioPreprocessor.highPass80Hz(rawPcm)
                    if (diarization != null) {
                        val words = engine.transcribeChunkWithTimestamps(pcm, startMs, cancelled)
                        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                        allTimedWords.addAll(words)
                    } else {
                        val text = engine.transcribeChunk(pcm, cancelled).trim()
                        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                        if (text.isNotEmpty()) {
                            val speakerId = alignSpeakerForWindow(startMs, endMs, existingTurns)
                            transcribedTurns.add(
                                AlignedTurn(
                                    speakerId = speakerId,
                                    startMs = startMs,
                                    endMs = endMs.coerceAtLeast(startMs),
                                    text = text,
                                    isProvisional = false,
                                ),
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
            return OfflineTranscribeOutcome.Error(t.message ?: t.javaClass.simpleName)
        }

        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled

        if (diarization != null) {
            if (allTimedWords.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            val aligned = resolveUnknownSpeakers(
                turns = TranscriptAligner.align(
                    words = allTimedWords,
                    segments = diarization.segments,
                ),
                diarizationSegments = diarization.segments,
            )
            if (aligned.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            val speakerNames = buildSpeakerNames(
                turns = aligned,
                matchedProfiles = diarization.matchedProfiles,
                defaultSpeakerName = defaultSpeakerName,
                speakerNameFormatter = speakerNameFormatter,
            )
            return OfflineTranscribeOutcome.Success(
                DictationTranscriptionEngine.Result(
                    turns = aligned,
                    speakerNames = speakerNames,
                    centroids = diarization.centroids,
                    languageHint = "multi",
                    matchedProfiles = diarization.matchedProfiles.mapValues { it.value.profileId },
                    diarizationWarning = diarizationWarning,
                ),
            )
        }

        if (transcribedTurns.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = mapOf("speaker_1" to defaultSpeakerName),
                centroids = emptyMap(),
                languageHint = "multi",
                diarizationWarning = diarizationWarning,
            ),
        )
    }

    override fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): DictationTranscriptionEngine.Result =
        when (val outcome = transcribeOffline(wavFile, defaultSpeakerName, enrolledProfiles = enrolledProfiles)) {
            is OfflineTranscribeOutcome.Success -> outcome.result
            else -> WavWaveformAndSegmentEngine.transcribeAndDiarize(
                wavFile = wavFile,
                enrolledProfiles = enrolledProfiles,
                defaultSpeakerName = defaultSpeakerName,
                segmentLabelFormatter = segmentLabelFormatter,
            )
        }
}
