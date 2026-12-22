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
 * - NVIDIA Nemotron 3.5 streaming ASR fed from the saved WAV (+ optional Sortformer diarizer)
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
        private const val NEMOTRON_CHUNK_MS = 560L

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
            val nemotronActive: Boolean = false,
        ) {
            val hasReadyBackend: Boolean
                get() = parakeetV3Active || nemotronActive || speechBackend != null
        }

        /**
         * The selected model wins; if it was removed, fall back to any other
         * downloaded model instead of dead-ending Transcribe. Nemotron is a
         * first-class saved-recording backend (the streaming engine is fed
         * from the WAV file), not live-captions-only.
         */
        internal fun resolveActiveBackend(
            choice: DictationAsrChoice,
            parakeetV3Ready: Boolean,
            tsttReady: Boolean,
            whistleReady: Boolean,
            nemotronReady: Boolean = false,
        ): ResolvedAsrBackend {
            val parakeet = ResolvedAsrBackend(parakeetV3Active = true, speechBackend = null)
            val nemotron = ResolvedAsrBackend(
                parakeetV3Active = false,
                speechBackend = null,
                nemotronActive = true,
            )
            val tstt = ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT)
            val whistle = ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT)
            val ready = mapOf(
                DictationAsrChoice.PARAKEET_V3 to (parakeetV3Ready to parakeet),
                DictationAsrChoice.NEMOTRON to (nemotronReady to nemotron),
                DictationAsrChoice.TSTT to (tsttReady to tstt),
                DictationAsrChoice.WHISTLE to (whistleReady to whistle),
            )
            val priority = when (choice) {
                DictationAsrChoice.NEMOTRON -> listOf(
                    DictationAsrChoice.NEMOTRON,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.WHISTLE,
                )
                DictationAsrChoice.TSTT -> listOf(
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON,
                    DictationAsrChoice.WHISTLE,
                )
                DictationAsrChoice.WHISTLE -> listOf(
                    DictationAsrChoice.WHISTLE,
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON,
                    DictationAsrChoice.TSTT,
                )
                DictationAsrChoice.AUTO, DictationAsrChoice.PARAKEET_V3 -> listOf(
                    DictationAsrChoice.PARAKEET_V3,
                    DictationAsrChoice.NEMOTRON,
                    DictationAsrChoice.TSTT,
                    DictationAsrChoice.WHISTLE,
                )
            }
            return priority.firstNotNullOfOrNull { candidate ->
                ready[candidate]?.takeIf { it.first }?.second
            } ?: ResolvedAsrBackend(false, null)
        }

        /**
         * Groups timed words into single-speaker turns, splitting on pauses
         * longer than [pauseGapMs]. Used when no diarization pack is present.
         */
        internal fun groupWordsIntoTurns(
            words: List<TimedWord>,
            speakerId: String = "speaker_1",
            pauseGapMs: Long = 1_200L,
        ): List<AlignedTurn> {
            val clean = words.filter { it.text.isNotBlank() }
                .sortedWith(compareBy<TimedWord>({ it.startMs }, { it.endMs }))
            if (clean.isEmpty()) return emptyList()
            val turns = ArrayList<AlignedTurn>()
            var turnStart = clean.first().startMs
            var turnEnd = clean.first().endMs
            val text = StringBuilder(clean.first().text.trim())
            for (word in clean.drop(1)) {
                if (word.startMs - turnEnd > pauseGapMs) {
                    turns.add(AlignedTurn(speakerId, turnStart, turnEnd, text.toString()))
                    turnStart = word.startMs
                    text.setLength(0)
                    text.append(word.text.trim())
                } else {
                    text.append(' ').append(word.text.trim())
                }
                turnEnd = maxOf(turnEnd, word.endMs)
            }
            turns.add(AlignedTurn(speakerId, turnStart, turnEnd, text.toString()))
            return turns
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
                nemotronReady = nemotronLiveAsrReady,
            )
            val tsttDownloading = TsttModelDownloader.isDownloading()
            return DictationAsrStatus(
                selectedChoice = choice,
                activeBackend = resolved.speechBackend,
                parakeetV3Ready = parakeetV3Ready,
                parakeetV3Active = resolved.parakeetV3Active,
                nemotronActive = resolved.nemotronActive,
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

        // A downloaded Nemotron diarization pack must also work for saved
        // recordings, not only as a live preview. When the pyannote pack is
        // absent (or failed) and ASR is not Nemotron itself, stream the WAV
        // through the Sortformer diarizer before opening the ASR model.
        // With Nemotron ASR the diarizer shares the mel pass below instead.
        var nemotronDiarSegments: List<DiarizationSegment>? = null
        if (diarization == null && !status.nemotronActive &&
            VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context).isReady()
        ) {
            onStageChanged?.invoke(TranscribeStage.DIARIZING)
            try {
                val segments = runNemotronDiarizerOverWav(wavFile, durationMs)
                if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                if (segments.isNotEmpty()) nemotronDiarSegments = segments
            } catch (t: Throwable) {
                if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                Log.w("OfflineSttDictation", "Nemotron diarization failed; single-speaker mode", t)
                if (diarizationWarning == null) {
                    diarizationWarning = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                }
            }
        }
        val diarSegments: List<DiarizationSegment>? = diarization?.segments ?: nemotronDiarSegments

        onStageChanged?.invoke(TranscribeStage.TRANSCRIBING)

        if (status.nemotronActive) {
            return transcribeWithNemotron(
                wavFile = wavFile,
                durationMs = durationMs,
                defaultSpeakerName = defaultSpeakerName,
                existingTurns = existingTurns,
                diarization = diarization,
                speakerNameFormatter = speakerNameFormatter,
                diarizationWarning = diarizationWarning,
                onStageChanged = onStageChanged,
            )
        }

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
                diarSegments = diarSegments,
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

        val speakerWindows: List<Pair<Pair<Long, Long>, String?>> = if (diarSegments != null) {
            NeuralSpeakerDiarizer.buildSpeakerPureAsrWindows(
                segments = diarSegments,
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


    /** Streams a saved WAV through the shared 128-bin log-mel front-end in 560 ms slices. */
    private fun forEachMelChunk(
        wavFile: File,
        durationMs: Long,
        action: (StreamingMelExtractor.MelChunk) -> Unit,
    ) {
        val hpf = DictationAudioPreprocessor.StreamingHighPassFilter()
        val mel = StreamingMelExtractor()
        var cursorMs = 0L
        while (cursorMs < durationMs && !cancelled.get()) {
            val endMs = minOf(durationMs, cursorMs + NEMOTRON_CHUNK_MS)
            val pcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, cursorMs, endMs)
            if (pcm.isEmpty()) break
            hpf.processInPlace(pcm)
            val chunk = mel.acceptSamples(pcm)
            if (chunk.frameCount > 0) action(chunk)
            cursorMs = endMs
        }
    }

    private fun runNemotronDiarizerOverWav(
        wavFile: File,
        durationMs: Long,
    ): List<DiarizationSegment> {
        val store = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
        val segments = ArrayList<DiarizationSegment>()
        NemotronStreamingDiarizer.open(store).use { diarizer ->
            forEachMelChunk(wavFile, durationMs) { chunk ->
                segments.addAll(diarizer.acceptMelChunk(chunk, cancelled))
            }
            if (!cancelled.get()) segments.addAll(diarizer.flush())
        }
        return segments
    }

    /**
     * Transcribes a saved recording with Nemotron by feeding the WAV file
     * through the same streaming pipeline used for live captions. Speaker
     * separation comes from the pyannote pack when present, otherwise from
     * the Nemotron diarizer sharing this mel pass.
     */
    @Suppress(
        "LongParameterList",
        "TooGenericExceptionCaught",
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
    )
    private fun transcribeWithNemotron(
        wavFile: File,
        durationMs: Long,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn>,
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        speakerNameFormatter: ((Int) -> String)?,
        diarizationWarning: String?,
        onStageChanged: ((TranscribeStage) -> Unit)?,
    ): OfflineTranscribeOutcome {
        val store = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        if (!store.isReady()) {
            return OfflineTranscribeOutcome.Unavailable("Nemotron ASR model pack is not installed")
        }
        val hint = LiveLanguageHint.fromWire(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("dictation_live_language", LiveLanguageHint.AUTO.wireName),
        )
        var warning = diarizationWarning
        val words = ArrayList<TimedWord>()
        val segments = ArrayList<DiarizationSegment>()
        if (diarization != null) segments.addAll(diarization.segments)
        var diarizer: NemotronStreamingDiarizer? = null
        try {
            if (diarization == null) {
                val diarStore = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
                if (diarStore.isReady()) {
                    onStageChanged?.invoke(TranscribeStage.DIARIZING)
                    try {
                        diarizer = NemotronStreamingDiarizer.open(diarStore)
                    } catch (t: Throwable) {
                        Log.w("OfflineSttDictation", "Nemotron diarizer unavailable", t)
                        if (warning == null) {
                            warning = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        }
                    }
                }
            }
            onStageChanged?.invoke(TranscribeStage.TRANSCRIBING)
            NemotronStreamingAsrEngine.open(context, store).use { engine ->
                forEachMelChunk(wavFile, durationMs) { chunk ->
                    words.addAll(engine.acceptMelChunk(chunk, hint, cancelled))
                    diarizer?.let { segments.addAll(it.acceptMelChunk(chunk, cancelled)) }
                }
                if (!cancelled.get()) {
                    words.addAll(engine.flush(hint, cancelled))
                    diarizer?.let { segments.addAll(it.flush()) }
                }
            }
        } catch (t: Throwable) {
            if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
            return OfflineTranscribeOutcome.Error(t.message ?: t.javaClass.simpleName)
        } finally {
            try {
                diarizer?.close()
            } catch (_: Throwable) {
            }
        }
        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
        if (words.none { it.text.isNotBlank() }) return OfflineTranscribeOutcome.NoSpeech

        val turns = if (segments.isNotEmpty()) {
            resolveUnknownSpeakers(
                turns = TranscriptAligner.align(words = words, segments = segments),
                diarizationSegments = segments,
            )
        } else {
            groupWordsIntoTurns(
                words = words,
                speakerId = alignSpeakerForWindow(0L, durationMs, existingTurns),
            )
        }
        if (turns.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = turns,
                speakerNames = buildSpeakerNames(
                    turns = turns,
                    matchedProfiles = diarization?.matchedProfiles ?: emptyMap(),
                    defaultSpeakerName = defaultSpeakerName,
                    speakerNameFormatter = speakerNameFormatter,
                ),
                centroids = diarization?.centroids ?: emptyMap(),
                languageHint = hint.wireName,
                matchedProfiles = diarization?.matchedProfiles?.mapValues { it.value.profileId }
                    ?: emptyMap(),
                diarizationWarning = warning,
            ),
        )
    }

    @Suppress(
        "LongParameterList",
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
    )
    private fun transcribeWithParakeetV3(
        wavFile: File,
        windows: List<Pair<Long, Long>>,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn>,
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        diarSegments: List<DiarizationSegment>? = diarization?.segments,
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
                    if (diarSegments != null) {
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

        if (diarSegments != null) {
            if (allTimedWords.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            val aligned = resolveUnknownSpeakers(
                turns = TranscriptAligner.align(
                    words = allTimedWords,
                    segments = diarSegments,
                ),
                diarizationSegments = diarSegments,
            )
            if (aligned.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            val speakerNames = buildSpeakerNames(
                turns = aligned,
                matchedProfiles = diarization?.matchedProfiles ?: emptyMap(),
                defaultSpeakerName = defaultSpeakerName,
                speakerNameFormatter = speakerNameFormatter,
            )
            return OfflineTranscribeOutcome.Success(
                DictationTranscriptionEngine.Result(
                    turns = aligned,
                    speakerNames = speakerNames,
                    centroids = diarization?.centroids ?: emptyMap(),
                    languageHint = "multi",
                    matchedProfiles = diarization?.matchedProfiles
                        ?.mapValues { it.value.profileId } ?: emptyMap(),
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
