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
            val req = choice.wireName
            fun resolved(
                parakeet: Boolean = false,
                nemotron: Boolean = false,
                speech: SpeechInputMode? = null,
                id: String?,
                isFallback: Boolean,
                reason: String,
                detail: String,
            ) = ResolvedAsrBackend(
                parakeetV3Active = parakeet,
                speechBackend = speech,
                nemotronOfflineFallbackActive = nemotron,
                offlineResolution = SpeechResolution(
                    requestedPackId = req,
                    resolvedPackId = id,
                    role = VoiceModelRole.OFFLINE_ASR,
                    isFallback = isFallback,
                    reasonCode = reason,
                    detail = detail,
                ),
            )

            return when (choice) {
                DictationAsrChoice.PARAKEET_V3 -> when {
                    parakeetV3Ready -> resolved(parakeet = true, id = "parakeet_v3", isFallback = false, reason = "EXACT_MATCH", detail = "Parakeet TDT v3 selected")
                    nemotronLiveAsrReady -> resolved(nemotron = true, id = "nemotron_live_asr", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_NEMOTRON", detail = "Parakeet not installed; using Nemotron 3.5 chunked offline fallback")
                    tsttReady -> resolved(speech = SpeechInputMode.TSTT_STT, id = "tstt", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_TSTT", detail = "Parakeet not installed; falling back to tstt")
                    whistleReady -> resolved(speech = SpeechInputMode.CACTUS_WHISTLE_STT, id = "whistle", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_WHISTLE", detail = "Parakeet not installed; falling back to Cactus Whistle")
                    else -> resolved(id = null, isFallback = false, reason = "NO_PACK_INSTALLED", detail = "No ASR pack installed")
                }
                DictationAsrChoice.NEMOTRON_LIVE -> when {
                    nemotronLiveAsrReady -> resolved(nemotron = true, id = "nemotron_live_asr", isFallback = false, reason = "EXACT_MATCH", detail = "Nemotron 3.5 selected (chunked offline)")
                    parakeetV3Ready -> resolved(parakeet = true, id = "parakeet_v3", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_PARAKEET", detail = "Nemotron not installed; falling back to Parakeet TDT v3")
                    tsttReady -> resolved(speech = SpeechInputMode.TSTT_STT, id = "tstt", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_TSTT", detail = "Nemotron not installed; falling back to tstt")
                    whistleReady -> resolved(speech = SpeechInputMode.CACTUS_WHISTLE_STT, id = "whistle", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_WHISTLE", detail = "Nemotron not installed; falling back to Cactus Whistle")
                    else -> resolved(id = null, isFallback = false, reason = "NO_PACK_INSTALLED", detail = "No ASR pack installed")
                }
                DictationAsrChoice.TSTT -> when {
                    tsttReady -> resolved(speech = SpeechInputMode.TSTT_STT, id = "tstt", isFallback = false, reason = "EXACT_MATCH", detail = "tstt selected")
                    parakeetV3Ready -> resolved(parakeet = true, id = "parakeet_v3", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_PARAKEET", detail = "tstt not installed; falling back to Parakeet TDT v3")
                    nemotronLiveAsrReady -> resolved(nemotron = true, id = "nemotron_live_asr", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_NEMOTRON", detail = "tstt not installed; using Nemotron 3.5 chunked offline fallback")
                    whistleReady -> resolved(speech = SpeechInputMode.CACTUS_WHISTLE_STT, id = "whistle", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_WHISTLE", detail = "tstt not installed; falling back to Cactus Whistle")
                    else -> resolved(id = null, isFallback = false, reason = "NO_PACK_INSTALLED", detail = "No ASR pack installed")
                }
                DictationAsrChoice.WHISTLE -> when {
                    whistleReady -> resolved(speech = SpeechInputMode.CACTUS_WHISTLE_STT, id = "whistle", isFallback = false, reason = "EXACT_MATCH", detail = "Cactus Whistle selected")
                    parakeetV3Ready -> resolved(parakeet = true, id = "parakeet_v3", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_PARAKEET", detail = "Whistle not installed; falling back to Parakeet TDT v3")
                    nemotronLiveAsrReady -> resolved(nemotron = true, id = "nemotron_live_asr", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_NEMOTRON", detail = "Whistle not installed; using Nemotron 3.5 chunked offline fallback")
                    tsttReady -> resolved(speech = SpeechInputMode.TSTT_STT, id = "tstt", isFallback = true, reason = "PREFERRED_NOT_INSTALLED_FALLBACK_TSTT", detail = "Whistle not installed; falling back to tstt")
                    else -> resolved(id = null, isFallback = false, reason = "NO_PACK_INSTALLED", detail = "No ASR pack installed")
                }
                DictationAsrChoice.AUTO -> when {
                    parakeetV3Ready -> resolved(parakeet = true, id = "parakeet_v3", isFallback = false, reason = "AUTO_BEST_OFFLINE", detail = "Auto selected Parakeet TDT v3")
                    nemotronLiveAsrReady -> resolved(nemotron = true, id = "nemotron_live_asr", isFallback = true, reason = "NEMOTRON_ONLY_READY", detail = "Using Nemotron 3.5 Streaming pack as chunked offline fallback")
                    tsttReady -> resolved(speech = SpeechInputMode.TSTT_STT, id = "tstt", isFallback = false, reason = "AUTO_BEST_OFFLINE", detail = "Auto selected tstt")
                    whistleReady -> resolved(speech = SpeechInputMode.CACTUS_WHISTLE_STT, id = "whistle", isFallback = false, reason = "AUTO_BEST_OFFLINE", detail = "Auto selected Cactus Whistle")
                    else -> resolved(id = null, isFallback = false, reason = "NO_PACK_INSTALLED", detail = "No ASR pack installed")
                }
            }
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
            val liveResolution = SpeechResolution(
                requestedPackId = choice.wireName,
                resolvedPackId = if (nemotronLiveAsrReady) "nemotron_live_asr" else null,
                role = VoiceModelRole.LIVE_ASR,
                isFallback = false,
                reasonCode = if (nemotronLiveAsrReady) "READY" else "NOT_INSTALLED",
                detail = if (nemotronLiveAsrReady) "Nemotron 3.5 Streaming ready" else "Nemotron 3.5 Streaming not installed",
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
                liveResolution = liveResolution,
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
        if (!diarizationStore.isReady()) {
            diarizationOutcome = DiarizationOutcome.SkippedNotInstalled("speaker_diarization")
            com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                context,
                com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                0L,
                "mode=offline,outcome=SKIPPED_NOT_INSTALLED",
            )
        } else {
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
                Log.w("OfflineSttDictation", "Neural diarization ran out of memory; falling back to single-speaker mode", oom)
                diarization = null
                diarizationWarning = "OutOfMemoryError"
                diarizationOutcome = DiarizationOutcome.Failed("DIARIZING", "OOM", "OutOfMemoryError")
                com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                    context,
                    com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                    System.currentTimeMillis() - diarStartMs,
                    "mode=offline,outcome=OOM",
                )
            } catch (e: Exception) {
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
            val pOutcome = transcribeWithParakeetV3(
                wavFile = wavFile,
                windows = windows,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                diarizationOutcome = diarizationOutcome,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
            )
            recordTranscribeBreadcrumb("parakeet_v3", transcribeStartMs, pOutcome, diarizationWarning)
            return pOutcome
        }

        if (status.nemotronOfflineFallbackActive) {
            val nemOutcome = NemotronOfflineFallback.transcribe(
                context = context,
                wavFile = wavFile,
                windows = windows,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                diarizationOutcome = diarizationOutcome,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
                cancelled = cancelled,
            )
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
            is OfflineTranscribeOutcome.Error -> "ERROR,err=${com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(outcome.message)}"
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

    private fun transcribeWithParakeetV3(
        wavFile: File,
        windows: List<Pair<Long, Long>>,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn>,
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        diarizationOutcome: DiarizationOutcome?,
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
                    diarizationOutcome = diarizationOutcome,
                ),
            )
        }

        if (transcribedTurns.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = buildSpeakerNames(transcribedTurns, emptyMap(), defaultSpeakerName, speakerNameFormatter),
                centroids = emptyMap(),
                languageHint = "multi",
                diarizationWarning = diarizationWarning,
                diarizationOutcome = diarizationOutcome,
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
