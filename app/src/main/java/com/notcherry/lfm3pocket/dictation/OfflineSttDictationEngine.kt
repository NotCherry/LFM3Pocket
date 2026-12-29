@file:Suppress("TooGenericExceptionCaught") // Catch Throwable for safe diagnostics.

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
import java.util.concurrent.atomic.AtomicBoolean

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
            val nemotronOfflineFallbackActive: Boolean = false,
            val offlineResolution: SpeechResolution? = null,
        )

        internal fun resolveOfflineWithReason(
            choice: DictationAsrChoice,
            parakeetV3Ready: Boolean,
            nemotronLiveAsrReady: Boolean,
            tsttReady: Boolean,
            whistleReady: Boolean,
        ): ResolvedAsrBackend {
            val priority = when (choice) {
                DictationAsrChoice.PARAKEET_V3 -> listOf(
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON_LIVE,
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.WHISTLE,
                )
                DictationAsrChoice.NEMOTRON_LIVE -> listOf(
                    DictationAsrChoice.NEMOTRON_LIVE,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.WHISTLE,
                )
                DictationAsrChoice.TSTT -> listOf(
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON_LIVE,
                    DictationAsrChoice.WHISTLE,
                )
                DictationAsrChoice.WHISTLE -> listOf(
                    DictationAsrChoice.WHISTLE,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON_LIVE,
                    DictationAsrChoice.TSTT,
                )
                DictationAsrChoice.AUTO -> listOf(
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON_LIVE,
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.WHISTLE,
                )
            }
            val readyMap = mapOf(
                DictationAsrChoice.PARAKEET_V3 to parakeetV3Ready,
                DictationAsrChoice.NEMOTRON_LIVE to nemotronLiveAsrReady,
                DictationAsrChoice.TSTT to tsttReady,
                DictationAsrChoice.WHISTLE to whistleReady,
            )
            val chosen = priority.firstOrNull { readyMap[it] == true }
            return buildResolvedBackend(choice, chosen)
        }

        internal fun resolveActiveBackend(
            choice: DictationAsrChoice,
            parakeetV3Ready: Boolean,
            tsttReady: Boolean,
            whistleReady: Boolean,
        ): ResolvedAsrBackend = resolveOfflineWithReason(
            choice = choice,
            parakeetV3Ready = parakeetV3Ready,
            nemotronLiveAsrReady = false,
            tsttReady = tsttReady,
            whistleReady = whistleReady,
        ).copy(offlineResolution = null)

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
            val resolved = resolveOfflineWithReason(
                choice = choice,
                parakeetV3Ready = parakeetV3Ready,
                nemotronLiveAsrReady = nemotronLiveAsrReady,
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
                nemotronOfflineFallbackActive = resolved.nemotronOfflineFallbackActive,
                offlineResolution = resolved.offlineResolution,
                liveResolution = liveResolutionFor(choice, nemotronLiveAsrReady),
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
        val offRes = status.offlineResolution
        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
            context,
            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_MODEL,
            0L,
            "req=${offRes?.requestedPackId ?: status.selectedChoice.wireName}," +
                "resolved=${offRes?.resolvedPackId ?: "none"}," +
                "fallback=${offRes?.isFallback ?: false}," +
                "reason=${offRes?.reasonCode ?: "UNKNOWN"}," +
                "parakeet=${status.parakeetV3Ready},nemotron=${status.nemotronLiveAsrReady}," +
                "diar=${status.diarizationReady},tstt=${status.tsttReady},whistle=${status.whistleReady}",
        )
        if (!status.hasReadyBackend) {
            return OfflineTranscribeOutcome.Unavailable("No offline ASR model installed")
        }

        val pcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) return OfflineTranscribeOutcome.NoSpeech

        val transcribeStartMs = System.currentTimeMillis()
        val maxChunkMs = if (status.parakeetV3Active || status.nemotronOfflineFallbackActive) 24_000L else 28_000L

        // Phase 1: Neural Speaker Diarization (pyannote-segmentation-3.0 + 3D-Speaker CAM++).
        // Runs and closes all diarization ONNX sessions BEFORE opening ~800 MB Parakeet/Nemotron.
        var diarization: NeuralSpeakerDiarizer.DiarizationResult? = null
        var diarizationWarning: String? = null
        var diarizationOutcome: DiarizationOutcome
        val diarizationStore = SpeakerDiarizationStore(context)
        val diarizationReady = diarizationStore.isReady()
        val preflight = if (diarizationReady) NeuralSpeakerDiarizer.preflightCheck(context) else null
        when {
            !diarizationReady -> {
                diarizationOutcome = DiarizationOutcome.SkippedNotInstalled("speaker_diarization")
                com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                    context,
                    com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                    0L,
                    "mode=offline,outcome=SKIPPED_NOT_INSTALLED",
                )
            }
            preflight is NeuralSpeakerDiarizer.PreflightResult.LowMemory -> {
                diarizationOutcome = DiarizationOutcome.SkippedLowMemory(
                    availMb = preflight.availMb,
                    requiredMb = preflight.requiredMb,
                )
                diarizationWarning = "low_memory_${preflight.availMb}mb"
                com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                    context,
                    com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                    0L,
                    "mode=offline,stage=PREFLIGHT,outcome=SKIPPED_LOW_MEMORY," +
                        "availMb=${preflight.availMb},reqMb=${preflight.requiredMb}",
                )
            }
            else -> {
                onStageChanged?.invoke(TranscribeStage.DIARIZING)
                val diarStartMs = System.currentTimeMillis()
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
                    val diarElapsed = System.currentTimeMillis() - diarStartMs
                    if (res.segments.isNotEmpty()) {
                        diarization = res
                        diarizationOutcome = DiarizationOutcome.Success(res, diarElapsed)
                        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                            context,
                            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                            diarElapsed,
                            "mode=offline,outcome=SUCCESS,segments=${res.segments.size},speakers=${res.centroids.size}",
                        )
                    } else {
                        diarizationWarning = "no_speakers_detected"
                        diarizationOutcome = DiarizationOutcome.NoSpeakersDetected(
                            reason = "empty_segments",
                            durationMs = durationMs,
                            activeSpeechMs = 0L,
                        )
                        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                            context,
                            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                            diarElapsed,
                            "mode=offline,outcome=NO_SPEAKERS_DETECTED,durMs=$durationMs",
                        )
                    }
                } catch (oom: OutOfMemoryError) {
                    if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                    Log.w(
                        "OfflineSttDictation",
                        "Neural diarization ran out of memory; falling back to single-speaker mode",
                        oom,
                    )
                    diarization = null
                    diarizationWarning = "OutOfMemoryError"
                    diarizationOutcome = DiarizationOutcome.Failed("DIARIZING", "OOM", "OutOfMemoryError")
                    com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                        context,
                        com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                        System.currentTimeMillis() - diarStartMs,
                        "mode=offline,outcome=OOM",
                    )
                } catch (e: Throwable) {
                    if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                    Log.w("OfflineSttDictation", "Neural diarization failed; falling back to single-speaker mode", e)
                    diarization = null
                    val errName = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(e.javaClass.simpleName)
                    diarizationWarning = errName
                    diarizationOutcome = DiarizationOutcome.Failed("DIARIZING", errName, e.message ?: errName)
                    com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                        context,
                        com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                        System.currentTimeMillis() - diarStartMs,
                        "mode=offline,outcome=FAILED,err=$errName",
                    )
                }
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
            val request = OfflineTranscribeRequest(
                wavFile = wavFile,
                windows = windows,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                diarizationOutcome = diarizationOutcome,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
            )
            val pOutcome = transcribeWithParakeetV3(request)
            recordTranscribeBreadcrumb("parakeet_v3", transcribeStartMs, pOutcome, diarizationWarning)
            return pOutcome
        }

        if (status.nemotronOfflineFallbackActive) {
            val request = OfflineTranscribeRequest(
                wavFile = wavFile,
                windows = windows,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                diarizationOutcome = diarizationOutcome,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
            )
            val nemOutcome = NemotronOfflineFallback.transcribe(context, request, cancelled)
            recordTranscribeBreadcrumb("nemotron_live_asr", transcribeStartMs, nemOutcome, diarizationWarning)
            return nemOutcome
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
        val finalOutcome = OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = speakerNames,
                centroids = diarization?.centroids ?: emptyMap(),
                languageHint = "en",
                matchedProfiles = diarization?.matchedProfiles?.mapValues { it.value.profileId } ?: emptyMap(),
                diarizationWarning = diarizationWarning,
                diarizationOutcome = diarizationOutcome,
            ),
        )
        recordTranscribeBreadcrumb(backend.wireName, transcribeStartMs, finalOutcome, diarizationWarning)
        return finalOutcome
    }

    private fun recordTranscribeBreadcrumb(
        packId: String,
        startMs: Long,
        outcome: OfflineTranscribeOutcome,
        diarizationWarning: String?,
    ) {
        val tag = when (outcome) {
            is OfflineTranscribeOutcome.Success -> "SUCCESS,turns=${outcome.result.turns.size}"
            OfflineTranscribeOutcome.NoSpeech -> "NO_SPEECH"
            OfflineTranscribeOutcome.Cancelled -> "CANCELLED"
            is OfflineTranscribeOutcome.Error -> {
                val safeErr = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(outcome.message)
                "ERROR,err=$safeErr"
            }
            is OfflineTranscribeOutcome.Unavailable -> "UNAVAILABLE"
        }
        val safeDiar = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(diarizationWarning)
        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
            context,
            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_TRANSCRIBE,
            System.currentTimeMillis() - startMs,
            "mode=offline,pack=$packId,outcome=$tag,diarWarn=$safeDiar",
        )
    }

    @Suppress("TooGenericExceptionCaught") // Must catch Throwable (including OOM/JNI errors) to report cleanly.
    private fun transcribeWithParakeetV3(request: OfflineTranscribeRequest): OfflineTranscribeOutcome {
        val store = ParakeetTdtV3Store(context)
        if (!store.isReady()) {
            return OfflineTranscribeOutcome.Unavailable("Parakeet TDT v3 model pack is not installed")
        }
        val transcribedTurns = ArrayList<AlignedTurn>(request.windows.size)
        val allTimedWords = ArrayList<TimedWord>()
        val failure = try {
            ParakeetTdtOnnxEngine.open(context, store).use { engine ->
                decodeParakeetWindows(engine, request, transcribedTurns, allTimedWords)
            }
        } catch (t: Throwable) {
            if (cancelled.get()) {
                OfflineTranscribeOutcome.Cancelled
            } else {
                OfflineTranscribeOutcome.Error(t.message ?: t.javaClass.simpleName)
            }
        }
        return failure ?: if (cancelled.get()) {
            OfflineTranscribeOutcome.Cancelled
        } else {
            NemotronOfflineFallback.buildOutcome(request, allTimedWords, transcribedTurns)
        }
    }

    private fun decodeParakeetWindows(
        engine: ParakeetTdtOnnxEngine,
        request: OfflineTranscribeRequest,
        transcribedTurns: MutableList<AlignedTurn>,
        allTimedWords: MutableList<TimedWord>,
    ): OfflineTranscribeOutcome? {
        var result: OfflineTranscribeOutcome? = null
        var index = 0
        while (result == null && index < request.windows.size) {
            val (startMs, endMs) = request.windows[index]
            index += 1
            val rawPcm = if (cancelled.get()) {
                FloatArray(0)
            } else {
                WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(request.wavFile, startMs, endMs)
            }
            result = when {
                cancelled.get() -> OfflineTranscribeOutcome.Cancelled
                rawPcm.isEmpty() -> null
                else -> decodeSingleParakeetWindow(
                    engine = engine,
                    pcm = DictationAudioPreprocessor.highPass80Hz(rawPcm),
                    startMs = startMs,
                    endMs = endMs,
                    request = request,
                    transcribedTurns = transcribedTurns,
                    allTimedWords = allTimedWords,
                )
            }
        }
        return result
    }

    @Suppress("LongParameterList")
    private fun decodeSingleParakeetWindow(
        engine: ParakeetTdtOnnxEngine,
        pcm: FloatArray,
        startMs: Long,
        endMs: Long,
        request: OfflineTranscribeRequest,
        transcribedTurns: MutableList<AlignedTurn>,
        allTimedWords: MutableList<TimedWord>,
    ): OfflineTranscribeOutcome? {
        val aborted = if (request.diarization != null) {
            val words = engine.transcribeChunkWithTimestamps(pcm, startMs, cancelled)
            if (!cancelled.get()) allTimedWords.addAll(words)
            cancelled.get()
        } else {
            val text = engine.transcribeChunk(pcm, cancelled).trim()
            if (!cancelled.get() && text.isNotEmpty()) {
                transcribedTurns.add(
                    AlignedTurn(
                        speakerId = alignSpeakerForWindow(startMs, endMs, request.existingTurns),
                        startMs = startMs,
                        endMs = endMs.coerceAtLeast(startMs),
                        text = text,
                        isProvisional = false,
                    ),
                )
            }
            cancelled.get()
        }
        return if (aborted) OfflineTranscribeOutcome.Cancelled else null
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

private fun backendMeta(chosen: DictationAsrChoice): Triple<String, String, String> = when (chosen) {
    DictationAsrChoice.PARAKEET_V3 -> Triple(
        "parakeet_v3",
        "PREFERRED_NOT_INSTALLED_FALLBACK_PARAKEET",
        "Parakeet TDT v3",
    )
    DictationAsrChoice.NEMOTRON_LIVE -> Triple(
        "nemotron_live_asr",
        "PREFERRED_NOT_INSTALLED_FALLBACK_NEMOTRON",
        "Nemotron 3.5 chunked offline fallback",
    )
    DictationAsrChoice.TSTT -> Triple("tstt", "PREFERRED_NOT_INSTALLED_FALLBACK_TSTT", "tstt")
    DictationAsrChoice.WHISTLE -> Triple(
        "whistle",
        "PREFERRED_NOT_INSTALLED_FALLBACK_WHISTLE",
        "Cactus Whistle",
    )
    DictationAsrChoice.AUTO -> Triple("parakeet_v3", "AUTO_BEST_OFFLINE", "Parakeet TDT v3")
}

private fun buildResolvedBackend(
    requested: DictationAsrChoice,
    chosen: DictationAsrChoice?,
): OfflineSttDictationEngine.Companion.ResolvedAsrBackend {
    val req = requested.wireName
    if (chosen == null) {
        return OfflineSttDictationEngine.Companion.ResolvedAsrBackend(
            parakeetV3Active = false,
            speechBackend = null,
            offlineResolution = SpeechResolution(
                requestedPackId = req,
                resolvedPackId = null,
                role = VoiceModelRole.OFFLINE_ASR,
                isFallback = false,
                reasonCode = "NO_PACK_INSTALLED",
                detail = "No ASR pack installed",
            ),
        )
    }
    val isAuto = requested == DictationAsrChoice.AUTO
    val isFallback = if (isAuto) chosen == DictationAsrChoice.NEMOTRON_LIVE else chosen != requested
    val (id, fallbackReason, label) = backendMeta(chosen)
    val reason = when {
        isAuto && chosen == DictationAsrChoice.NEMOTRON_LIVE -> "NEMOTRON_ONLY_READY"
        isAuto -> "AUTO_BEST_OFFLINE"
        chosen == requested -> "EXACT_MATCH"
        else -> fallbackReason
    }
    val detail = when {
        isAuto -> "Auto selected $label"
        chosen == requested -> "$label selected"
        else -> "${requested.wireName} not installed; falling back to $label"
    }
    return OfflineSttDictationEngine.Companion.ResolvedAsrBackend(
        parakeetV3Active = chosen == DictationAsrChoice.PARAKEET_V3,
        speechBackend = when (chosen) {
            DictationAsrChoice.TSTT -> SpeechInputMode.TSTT_STT
            DictationAsrChoice.WHISTLE -> SpeechInputMode.CACTUS_WHISTLE_STT
            else -> null
        },
        nemotronOfflineFallbackActive = chosen == DictationAsrChoice.NEMOTRON_LIVE,
        offlineResolution = SpeechResolution(
            requestedPackId = req,
            resolvedPackId = id,
            role = VoiceModelRole.OFFLINE_ASR,
            isFallback = isFallback,
            reasonCode = reason,
            detail = detail,
        ),
    )
}

private fun liveResolutionFor(choice: DictationAsrChoice, ready: Boolean): SpeechResolution =
    SpeechResolution(
        requestedPackId = choice.wireName,
        resolvedPackId = if (ready) "nemotron_live_asr" else null,
        role = VoiceModelRole.LIVE_ASR,
        isFallback = false,
        reasonCode = if (ready) "READY" else "NOT_INSTALLED",
        detail = if (ready) {
            "Nemotron 3.5 Streaming ready"
        } else {
            "Nemotron 3.5 Streaming not installed"
        },
    )
