package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.content.Intent
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.TsttModelManifest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Saved-session operations for [DictationSessionController]: speaker
 * rename/merge/enroll, delete, export, offline transcription on the
 * host's `hanami-dictation-asr` executor, and chat handoff. The shared
 * UI state holder stays in the host controller.
 */
@Suppress("LongParameterList", "ConstructorParameterNaming")
internal class DictationSessions(
    private val appContext: Context,
    private val ioExecutor: ExecutorService,
    private val asrExecutor: ExecutorService,
    private val repository: MeetingTranscriptRepository,
    private val _state: MutableStateFlow<DictationSessionController.UiState>,
    private val activeDownloadingTsttVariant: () -> TsttModelManifest.Variant?,
    private val refreshSessions: (String?) -> Unit,
) {
    @Volatile
    private var transcribeCancel: AtomicBoolean? = null

    @Suppress("TooGenericExceptionCaught")
    fun renameSpeakers(sessionId: String, updated: Map<String, String>) {
        ioExecutor.execute {
            try {
                updated.forEach { (id, name) -> repository.renameSpeaker(sessionId, id, name) }
                refreshSessions(sessionId)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun mergeSpeakers(sessionId: String, sourceId: String, targetId: String) {
        ioExecutor.execute {
            try {
                repository.mergeSpeakers(sessionId, sourceId, targetId)
                refreshSessions(sessionId)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun enrollSpeaker(sessionId: String, speaker: SessionSpeakerEntity) {
        ioExecutor.execute {
            try {
                val ok = repository.enrollSpeaker(sessionId, speaker)
                if (!ok) {
                    _state.update {
                        it.copy(statusMessage = appContext.getString(R.string.dictation_enroll_requires_embedding))
                    }
                } else {
                    refreshSessions(sessionId)
                }
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun deleteSession(sessionId: String, onDeleted: () -> Unit) {
        ioExecutor.execute {
            try {
                repository.deleteSession(sessionId, DictationFileHandoff.exportsDirectory(appContext))
                val list = repository.listSessions()
                _state.update { prev ->
                    prev.copy(
                        sessions = list,
                        activeBundle = if (prev.activeBundle?.session?.id == sessionId) null else prev.activeBundle,
                    )
                }
                onDeleted()
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun exportFileAsync(
        bundle: MeetingSessionBundle,
        format: ExportFormat,
        content: String,
        chooserTitle: String,
        onReadyIntent: (Intent) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val file = DictationFileHandoff.writeExportFile(
                    context = appContext,
                    sessionId = bundle.session.id,
                    sessionTitle = bundle.session.title,
                    format = format,
                    content = content,
                )
                val intent = DictationFileHandoff.buildShareExportIntent(
                    context = appContext,
                    file = file,
                    format = format,
                    chooserTitle = chooserTitle,
                )
                onReadyIntent(intent)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught", "MaxLineLength")
    fun transcribeSession(sessionId: String) {
        if (_state.value.isTranscribing || _state.value.isSaving || _state.value.isRecording) return
        val cancel = AtomicBoolean(false)
        transcribeCancel = cancel
        _state.update {
            it.copy(
                isTranscribing = true,
                statusMessage = appContext.getString(R.string.dictation_transcribing_status),
            )
        }
        asrExecutor.execute {
            try {
                val bundle = repository.loadBundle(sessionId)
                if (bundle == null) {
                    _state.update { it.copy(isTranscribing = false, statusMessage = null) }
                    return@execute
                }
                val wavFile = File(bundle.session.wavPath)
                if (!wavFile.isFile) {
                    _state.update {
                        it.copy(
                            isTranscribing = false,
                            statusMessage = appContext.getString(R.string.dictation_recording_empty),
                        )
                    }
                    return@execute
                }
                val enrolledProfiles = MeetingTranscriptDatabase.get(appContext).dao()
                    .listEnrolledSpeakers()
                    .map {
                        EnrolledVoiceprint(
                            profileId = it.id,
                            displayName = it.displayName,
                            embedding = MeetingTranscriptDatabase.bytesToFloatArray(it.embeddingBlob),
                        )
                    }
                val speakerFormatter: (Int) -> String = { idx ->
                    appContext.getString(R.string.dictation_default_speaker_name, idx)
                }
                val outcome = OfflineSttDictationEngine(appContext, cancel).transcribeOffline(
                    wavFile = wavFile,
                    defaultSpeakerName = speakerFormatter(1),
                    existingTurns = bundle.alignedTurns(),
                    enrolledProfiles = enrolledProfiles,
                    speakerNameFormatter = speakerFormatter,
                    onStageChanged = { stage ->
                        val msg = when (stage) {
                            TranscribeStage.DIARIZING -> appContext.getString(R.string.dictation_diarizing_status)
                            TranscribeStage.TRANSCRIBING -> appContext.getString(R.string.dictation_transcribing_status)
                        }
                        _state.update { it.copy(statusMessage = msg) }
                    },
                )
                when (outcome) {
                    is OfflineTranscribeOutcome.Cancelled -> {
                        _state.update {
                            it.copy(
                                isTranscribing = false,
                                statusMessage = appContext.getString(R.string.dictation_transcribe_cancelled),
                            )
                        }
                    }
                    is OfflineTranscribeOutcome.Error -> {
                        // Never overwrite an existing session transcript on STT error.
                        _state.update {
                            it.copy(
                                isTranscribing = false,
                                statusMessage = outcome.message,
                            )
                        }
                    }
                    is OfflineTranscribeOutcome.Unavailable -> {
                        _state.update {
                            it.copy(
                                isTranscribing = false,
                                statusMessage = outcome.message,
                            )
                        }
                    }
                    is OfflineTranscribeOutcome.NoSpeech -> {
                        // Preserve any existing transcript or audio-only segments untouched.
                        _state.update {
                            it.copy(
                                isTranscribing = false,
                                statusMessage = appContext.getString(R.string.dictation_transcribe_no_speech),
                            )
                        }
                    }
                    is OfflineTranscribeOutcome.Success -> {
                        val analyzed = outcome.result
                        repository.updateSessionTranscript(
                            sessionId = sessionId,
                            turns = analyzed.turns,
                            speakerNames = analyzed.speakerNames,
                            defaultSpeakerFormatter = speakerFormatter,
                            centroids = analyzed.centroids,
                            languageHint = analyzed.languageHint,
                            status = "TRANSCRIBED",
                            enrolledProfileIds = analyzed.matchedProfiles,
                            replaceSpeakers = analyzed.centroids.isNotEmpty(),
                        )
                        val list = repository.listSessions()
                        val refreshed = repository.loadBundle(sessionId)
                        _state.update {
                            it.copy(
                                isTranscribing = false,
                                sessions = list,
                                activeBundle = if (it.activeBundle?.session?.id == sessionId) refreshed else it.activeBundle,
                                asrStatus = OfflineSttDictationEngine.inspectStatus(
                                    appContext,
                                    it.asrStatus.downloadProgressText,
                                    activeDownloadingTsttVariant(),
                                ),
                                lastDiarizationSummary = if (it.activeBundle?.session?.id == sessionId) {
                                    toDiarizationSummary(sessionId, analyzed.diarizationOutcome)
                                } else {
                                    it.lastDiarizationSummary
                                },
                                statusMessage = formatDiarizationNotice(analyzed),
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        isTranscribing = false,
                        statusMessage = t.message
                            ?: appContext.getString(R.string.dictation_save_failed),
                    )
                }
            } finally {
                if (transcribeCancel === cancel) transcribeCancel = null
            }
        }
    }

    private fun toDiarizationSummary(
        sessionId: String,
        outcome: DiarizationOutcome?,
    ): DictationSessionController.SessionDiarizationSummary? = when (outcome) {
        is DiarizationOutcome.Success -> DictationSessionController.SessionDiarizationSummary(
            sessionId = sessionId,
            isFallback = false,
            code = "SUCCESS",
            detail = "elapsed=${outcome.elapsedMs}ms",
        )
        is DiarizationOutcome.NoSpeakersDetected -> DictationSessionController.SessionDiarizationSummary(
            sessionId = sessionId,
            isFallback = true,
            code = "NO_SPEAKERS_DETECTED",
            detail = "dur=${outcome.durationMs}ms",
        )
        is DiarizationOutcome.SkippedLowMemory -> DictationSessionController.SessionDiarizationSummary(
            sessionId = sessionId,
            isFallback = true,
            code = "SKIPPED_LOW_MEMORY",
            detail = "avail=${outcome.availMb}MB, req=${outcome.requiredMb}MB",
        )
        is DiarizationOutcome.Failed -> DictationSessionController.SessionDiarizationSummary(
            sessionId = sessionId,
            isFallback = true,
            code = outcome.errorCode,
            detail = "stage=${outcome.stage}",
        )
        is DiarizationOutcome.SkippedNotInstalled, null -> null
    }

    private fun formatDiarizationNotice(analyzed: DictationTranscriptionEngine.Result): String? {
        val reason = when (val outcome = analyzed.diarizationOutcome) {
            is DiarizationOutcome.NoSpeakersDetected -> appContext.getString(R.string.dictation_diar_reason_no_speakers)
            is DiarizationOutcome.SkippedLowMemory -> appContext.getString(
                R.string.dictation_diar_reason_low_memory,
                outcome.availMb,
                outcome.requiredMb,
            )
            is DiarizationOutcome.Failed -> if (outcome.errorCode == "OOM") {
                appContext.getString(R.string.dictation_diar_reason_oom)
            } else {
                appContext.getString(R.string.dictation_diar_reason_error)
            }
            is DiarizationOutcome.Success, is DiarizationOutcome.SkippedNotInstalled, null -> null
        }
        return if (reason != null) {
            appContext.getString(R.string.dictation_diarization_fallback_notice, reason)
        } else if (analyzed.diarizationWarning != null) {
            appContext.getString(
                R.string.dictation_diarization_fallback_notice,
                appContext.getString(R.string.dictation_diar_reason_error),
            )
        } else {
            null
        }
    }

    fun cancelTranscription() {
        transcribeCancel?.set(true)
    }

    @Suppress("TooGenericExceptionCaught")
    fun prepareChatHandoffAsync(
        bundle: MeetingSessionBundle,
        draftPrompt: String,
        onReadyIntent: (Intent) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val intent = DictationFileHandoff.prepareHanamiChatIntent(
                    context = appContext,
                    bundle = bundle,
                    draftPrompt = draftPrompt,
                )
                onReadyIntent(intent)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }
}
