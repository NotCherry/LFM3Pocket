package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.TsttModelManifest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Recording and external-audio import for [DictationSessionController]:
 * live-captions settings, recorder lifecycle, save-first persistence
 * (ADR 0063/0064), and the auto-transcription kickoff. Background work
 * stays on the host's `hanami-dictation-io` executor; the shared UI state
 * holder stays in the host controller.
 */
@Suppress("LongParameterList", "ConstructorParameterNaming")
internal class DictationRecording(
    private val appContext: Context,
    private val ioExecutor: ExecutorService,
    private val repository: MeetingTranscriptRepository,
    private val recorder: DictationAudioRecorder,
    private val liveCoordinator: LiveDictationCoordinator,
    private val dictationPrefs: SharedPreferences,
    private val _state: MutableStateFlow<DictationSessionController.UiState>,
    private val _liveMeter: MutableStateFlow<DictationSessionController.LiveMeterState>,
    private val activeDownloadingTsttVariant: () -> TsttModelManifest.Variant?,
    private val transcribeSession: (String) -> Unit,
) {
    @Volatile
    private var activeRecordingFile: File? = null

    fun setLiveCaptionsEnabled(enabled: Boolean) {
        dictationPrefs.edit().putBoolean("dictation_live_captions_enabled", enabled).apply()
        _state.update { it.copy(liveCaptionsEnabled = enabled) }
    }

    fun setLiveLanguage(hint: LiveLanguageHint) {
        dictationPrefs.edit().putString("dictation_live_language", hint.wireName).apply()
        _state.update { it.copy(liveLanguage = hint) }
    }

    @Suppress("LongMethod")
    fun startRecording(): Boolean {
        if (recorder.isRecording() || _state.value.isSaving || _state.value.isImporting) return false
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val wavFile = File(File(appContext.filesDir, "dictation/recordings"), "rec_$stamp.wav")
        activeRecordingFile = wavFile
        DictationRecordingService.start(appContext)
        val snapshot = _state.value
        _liveMeter.value = DictationSessionController.LiveMeterState()
        _state.update {
            it.copy(
                liveSnapshot = LiveTranscriptSnapshot(),
                statusMessage = null,
            )
        }
        val liveStarted = if (snapshot.liveCaptionsEnabled && snapshot.asrStatus.nemotronLiveAsrReady) {
            liveCoordinator.start(snapshot.liveLanguage) { liveSnap ->
                _state.update { it.copy(liveSnapshot = liveSnap) }
            }
        } else {
            false
        }
        val ring = FloatArray(56) { 0.08f }
        var lastEmitMs = -80L
        var peakRms = 0f
        var anySpeech = false
        val started = recorder.start(
            outputFile = wavFile,
            onLevel = { rms, elapsed, speech ->
                peakRms = maxOf(peakRms, rms)
                anySpeech = anySpeech || speech
                if (elapsed - lastEmitMs >= 80L || lastEmitMs < 0L) {
                    System.arraycopy(ring, 1, ring, 0, ring.size - 1)
                    ring[ring.lastIndex] = peakRms
                    _liveMeter.value = DictationSessionController.LiveMeterState(
                        elapsedMs = elapsed,
                        speechActive = anySpeech,
                        bars = ring.copyOf(),
                    )
                    lastEmitMs = elapsed
                    peakRms = 0f
                    anySpeech = false
                }
            },
            onError = { err ->
                if (liveStarted) {
                    liveCoordinator.stopAndFinalize(discard = true)
                }
                DictationRecordingService.stop(appContext)
                _state.update {
                    it.copy(
                        isRecording = false,
                        statusMessage = appContext.getString(R.string.dictation_recording_error, err),
                    )
                }
            },
            onPcmFrame = if (liveStarted) {
                { buf, n -> liveCoordinator.pushPcm16(buf, n) }
            } else {
                null
            },
        )
        if (started) {
            _state.update { it.copy(isRecording = true) }
        } else {
            if (liveStarted) {
                liveCoordinator.stopAndFinalize(discard = true)
            }
            DictationRecordingService.stop(appContext)
            activeRecordingFile = null
        }
        return started
    }

    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun stopAndSaveRecording(onSaved: (sessionId: String) -> Unit) {
        if (!recorder.isRecording() && !_state.value.isRecording) return
        val selectedLiveLang = _state.value.liveLanguage
        _state.update {
            it.copy(
                isRecording = false,
                isSaving = true,
                statusMessage = appContext.getString(R.string.dictation_refining_status),
            )
        }
        ioExecutor.execute {
            try {
                val result = recorder.stop()
                val finalLive = liveCoordinator.stopAndFinalize(discard = false)
                DictationRecordingService.stop(appContext)
                activeRecordingFile = null
                if (result == null || !result.wavFile.isFile) {
                    _state.update {
                        it.copy(
                            isSaving = false,
                            liveSnapshot = LiveTranscriptSnapshot(),
                            statusMessage = appContext.getString(R.string.dictation_recording_empty),
                        )
                    }
                    return@execute
                }
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                val title = appContext.getString(R.string.dictation_default_session_title, stamp)
                val liveTurns = finalLive.snapshot.allTurns().map { it.copy(isProvisional = false) }
                // Only accept live turns as final when live mode finished cleanly with zero drops,
                // zero thermal/OOM/runtime aborts, no join timeout, and full audio coverage.
                val liveCoveredAudio = finalLive.streamCursorMs >= (result.durationMs - 2_500L).coerceAtLeast(0L)
                val canCommitLiveAsFinal = finalLive.isCleanComplete && liveCoveredAudio && liveTurns.isNotEmpty()
                if (canCommitLiveAsFinal) {
                    val speakerFormatter: (Int) -> String = { idx ->
                        appContext.getString(R.string.dictation_default_speaker_name, idx)
                    }
                    val speakerNames = OfflineSttDictationEngine.buildSpeakerNames(
                        turns = liveTurns,
                        matchedProfiles = emptyMap(),
                        defaultSpeakerName = speakerFormatter(1),
                        speakerNameFormatter = speakerFormatter,
                    )
                    val resolvedLangHint = when (selectedLiveLang) {
                        LiveLanguageHint.POLISH -> "pl"
                        LiveLanguageHint.ENGLISH -> "en"
                        LiveLanguageHint.AUTO -> "multi"
                    }
                    val savedId = repository.saveSession(
                        title = title,
                        durationMs = result.durationMs,
                        wavPath = result.wavFile.absolutePath,
                        turns = liveTurns,
                        speakerNames = speakerNames,
                        defaultSpeakerFormatter = speakerFormatter,
                        centroids = emptyMap(),
                        languageHint = resolvedLangHint,
                        status = "LIVE_TRANSCRIBED",
                    )
                    val list = repository.listSessions()
                    val bundle = repository.loadBundle(savedId)
                    val bars = WavWaveformAndSegmentEngine.extractWaveformBars(result.wavFile, 72)
                    val asrStatus = OfflineSttDictationEngine.inspectStatus(
                        appContext,
                        _state.value.asrStatus.downloadProgressText,
                        activeDownloadingTsttVariant(),
                    )
                    _state.update {
                        it.copy(
                            isSaving = false,
                            liveSnapshot = LiveTranscriptSnapshot(),
                            sessions = list,
                            activeBundle = bundle,
                            waveformBars = bars,
                            asrStatus = asrStatus,
                            statusMessage = null,
                        )
                    }
                    onSaved(savedId)
                } else {
                    val savedId = persistAnalyzedWavAndRefresh(
                        title = title,
                        durationMs = result.durationMs,
                        wavFile = result.wavFile,
                        clearSaving = true,
                        clearImporting = false,
                        overrideStatus = null,
                        onSaved = onSaved,
                    )
                    maybeStartAutoTranscription(savedId)
                }
            } catch (t: Throwable) {
                DictationRecordingService.stop(appContext)
                _state.update {
                    it.copy(
                        isSaving = false,
                        statusMessage = t.message
                            ?: appContext.getString(R.string.dictation_save_failed),
                    )
                }
            }
        }
    }

    fun discardActiveRecording(onDiscarded: () -> Unit) {
        _state.update {
            it.copy(
                isRecording = false,
                isSaving = false,
                liveSnapshot = LiveTranscriptSnapshot(),
                statusMessage = null,
            )
        }
        ioExecutor.execute {
            try {
                val fileToDelete = activeRecordingFile
                recorder.stop()
                liveCoordinator.stopAndFinalize(discard = true)
                DictationRecordingService.stop(appContext)
                activeRecordingFile = null
                if (fileToDelete != null && fileToDelete.exists()) {
                    fileToDelete.delete()
                }
            } catch (_: Throwable) {
            } finally {
                onDiscarded()
            }
        }
    }

    @Volatile
    private var importCancel: AtomicBoolean? = null

    fun cancelImport() {
        importCancel?.set(true)
    }

    /**
     * Imports an external audio file (WAV/M4A/MP3/OGG/AAC/FLAC) via SAF, converts it to
     * canonical 16 kHz mono PCM16 WAV on `hanami-dictation-io`, persists the session
     * save-first (ADR 0063/0064), and kicks off offline ASR when an engine is ready.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught")
    fun importAudioFile(uri: Uri, onImported: (sessionId: String) -> Unit) {
        if (_state.value.isImporting || _state.value.isSaving || _state.value.isRecording) return
        val cancelFlag = AtomicBoolean(false)
        importCancel = cancelFlag
        _state.update {
            it.copy(
                isImporting = true,
                statusMessage = appContext.getString(R.string.dictation_importing_status),
            )
        }
        ioExecutor.execute {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val shortId = java.util.UUID.randomUUID().toString().take(8)
            val wavFile = File(File(appContext.filesDir, "dictation/recordings"), "imp_${stamp}_$shortId.wav")
            var savedSessionId: String? = null
            try {
                val fallbackDate = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                val fallbackTitle = appContext.getString(R.string.dictation_default_session_title, fallbackDate)

                val imported = DictationAudioImporter.importAudioUri(
                    context = appContext,
                    uri = uri,
                    outputWavFile = wavFile,
                    fallbackTitle = fallbackTitle,
                    cancelled = cancelFlag,
                )
                if (cancelFlag.get()) {
                    throw java.util.concurrent.CancellationException("Import cancelled")
                }
                val id = persistAnalyzedWavAndRefresh(
                    title = imported.displayTitle,
                    durationMs = imported.durationMs,
                    wavFile = imported.wavFile,
                    clearSaving = false,
                    clearImporting = true,
                    overrideStatus = if (imported.truncated) {
                        appContext.getString(R.string.dictation_import_truncated)
                    } else {
                        null
                    },
                    onSaved = onImported,
                )
                savedSessionId = id
                maybeStartAutoTranscription(id)
            } catch (_: java.util.concurrent.CancellationException) {
                if (savedSessionId == null && wavFile.exists()) {
                    try {
                        wavFile.delete()
                    } catch (_: Throwable) {
                    }
                }
                _state.update {
                    it.copy(
                        isImporting = false,
                        statusMessage = appContext.getString(R.string.dictation_import_cancelled),
                    )
                }
            } catch (t: Throwable) {
                // Ensure no orphan WAV (up to ~230 MB) remains if DB save or analysis failed.
                if (savedSessionId == null && wavFile.exists()) {
                    try {
                        wavFile.delete()
                    } catch (_: Throwable) {
                    }
                }
                val reason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                _state.update {
                    it.copy(
                        isImporting = false,
                        statusMessage = appContext.getString(R.string.dictation_import_failed, reason),
                    )
                }
            } finally {
                if (importCancel === cancelFlag) importCancel = null
            }
        }
    }

    /**
     * Shared save-first helper (ADR 0063) for both live recording stop and external audio import.
     */
    @Suppress("LongParameterList")
    private fun persistAnalyzedWavAndRefresh(
        title: String,
        durationMs: Long,
        wavFile: File,
        clearSaving: Boolean,
        clearImporting: Boolean,
        overrideStatus: String?,
        onSaved: (sessionId: String) -> Unit,
    ): String {
        val enrolled = MeetingTranscriptDatabase.get(appContext).dao()
            .listEnrolledSpeakers()
            .map {
                EnrolledVoiceprint(
                    profileId = it.id,
                    displayName = it.displayName,
                    embedding = MeetingTranscriptDatabase.bytesToFloatArray(it.embeddingBlob),
                )
            }
        val analyzed = WavWaveformAndSegmentEngine.transcribeAndDiarize(
            wavFile = wavFile,
            enrolledProfiles = enrolled,
            defaultSpeakerName = appContext.getString(R.string.dictation_default_speaker_name, 1),
            segmentLabelFormatter = { idx ->
                appContext.getString(R.string.dictation_audio_segment_label, idx)
            },
        )
        val id = repository.saveSession(
            title = title,
            durationMs = durationMs,
            wavPath = wavFile.absolutePath,
            turns = analyzed.turns,
            speakerNames = analyzed.speakerNames,
            defaultSpeakerFormatter = { idx ->
                appContext.getString(R.string.dictation_default_speaker_name, idx)
            },
            centroids = analyzed.centroids,
            languageHint = analyzed.languageHint,
            status = "RECORDED",
        )
        val list = repository.listSessions()
        val bundle = repository.loadBundle(id)
        val bars = WavWaveformAndSegmentEngine.extractWaveformBars(wavFile, 72)
        val asrStatus = OfflineSttDictationEngine.inspectStatus(
            appContext,
            _state.value.asrStatus.downloadProgressText,
            activeDownloadingTsttVariant(),
        )
        _state.update {
            it.copy(
                isSaving = if (clearSaving) false else it.isSaving,
                isImporting = if (clearImporting) false else it.isImporting,
                sessions = list,
                activeBundle = bundle,
                waveformBars = bars,
                asrStatus = asrStatus,
                statusMessage = overrideStatus,
            )
        }
        onSaved(id)
        return id
    }

    private fun maybeStartAutoTranscription(sessionId: String) {
        val cur = _state.value
        if (!cur.asrStatus.hasReadyBackend) return
        if (cur.isTranscribing) {
            _state.update {
                it.copy(statusMessage = appContext.getString(R.string.dictation_import_asr_busy))
            }
        } else {
            transcribeSession(sessionId)
        }
    }
}
