package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.MeetingSessionEntity
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.TsttModelManifest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Process-scoped dictation session controller.
 *
 * Owns [DictationAudioRecorder], the microphone [DictationRecordingService], and a
 * dedicated `hanami-dictation-io` executor (never `ModelRuntime.worker()`).
 * Recording, WAV checkpointing, DB writes, and file exports survive screen rotation,
 * backgrounding, and leaving `DictationScreen`.
 *
 * Implementation is split into [DictationDownloads], [DictationRecording],
 * and [DictationSessions]; this host owns the shared state holder,
 * executors, and repository, and delegates the public API to them.
 */
class DictationSessionController private constructor(
    private val appContext: Context,
) {
    companion object {
        @Volatile
        private var instance: DictationSessionController? = null

        fun get(context: Context): DictationSessionController =
            instance ?: synchronized(this) {
                instance ?: DictationSessionController(context.applicationContext)
                    .also { instance = it }
            }
    }

    data class LiveMeterState(
        val elapsedMs: Long = 0L,
        val speechActive: Boolean = false,
        val bars: FloatArray = FloatArray(56) { 0.08f },
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is LiveMeterState) return false
            return elapsedMs == other.elapsedMs &&
                speechActive == other.speechActive &&
                bars.contentEquals(other.bars)
        }

        override fun hashCode(): Int {
            var result = elapsedMs.hashCode()
            result = 31 * result + speechActive.hashCode()
            result = 31 * result + bars.contentHashCode()
            return result
        }
    }

    /** Lightweight session-scoped diarization summary (no FloatArray centroids retained in UI state). */
    data class SessionDiarizationSummary(
        val sessionId: String,
        val isFallback: Boolean,
        val code: String,
        val detail: String,
    )

    data class UiState(
        val sessions: List<MeetingSessionEntity> = emptyList(),
        val activeBundle: MeetingSessionBundle? = null,
        val waveformBars: FloatArray = FloatArray(72) { 0.14f },
        val isRecording: Boolean = false,
        val isSaving: Boolean = false,
        val isImporting: Boolean = false,
        val isTranscribing: Boolean = false,
        val asrStatus: DictationAsrStatus = DictationAsrStatus(),
        val liveCaptionsEnabled: Boolean = true,
        val liveLanguage: LiveLanguageHint = LiveLanguageHint.AUTO,
        val liveSnapshot: LiveTranscriptSnapshot = LiveTranscriptSnapshot(),
        val lastDiarizationSummary: SessionDiarizationSummary? = null,
        val statusMessage: String? = null,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is UiState) return false
            return sessions == other.sessions &&
                activeBundle == other.activeBundle &&
                waveformBars.contentEquals(other.waveformBars) &&
                isRecording == other.isRecording &&
                isSaving == other.isSaving &&
                isImporting == other.isImporting &&
                isTranscribing == other.isTranscribing &&
                asrStatus == other.asrStatus &&
                liveCaptionsEnabled == other.liveCaptionsEnabled &&
                liveLanguage == other.liveLanguage &&
                liveSnapshot == other.liveSnapshot &&
                lastDiarizationSummary == other.lastDiarizationSummary &&
                statusMessage == other.statusMessage
        }

        override fun hashCode(): Int {
            var result = sessions.hashCode()
            result = 31 * result + (activeBundle?.hashCode() ?: 0)
            result = 31 * result + waveformBars.contentHashCode()
            result = 31 * result + isRecording.hashCode()
            result = 31 * result + isSaving.hashCode()
            result = 31 * result + isImporting.hashCode()
            result = 31 * result + isTranscribing.hashCode()
            result = 31 * result + asrStatus.hashCode()
            result = 31 * result + liveCaptionsEnabled.hashCode()
            result = 31 * result + liveLanguage.hashCode()
            result = 31 * result + liveSnapshot.hashCode()
            result = 31 * result + (lastDiarizationSummary?.hashCode() ?: 0)
            result = 31 * result + (statusMessage?.hashCode() ?: 0)
            return result
        }
    }

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hanami-dictation-io").apply { isDaemon = true }
    }
    private val asrExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hanami-dictation-asr").apply { isDaemon = true }
    }
    private val repository = MeetingTranscriptRepository(
        MeetingTranscriptDatabase.get(appContext).dao(),
    )
    private val recorder = DictationAudioRecorder()
    private val liveCoordinator = LiveDictationCoordinator(appContext)
    private val dictationPrefs = appContext.getSharedPreferences("dictation_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(
            liveCaptionsEnabled = dictationPrefs.getBoolean("dictation_live_captions_enabled", true),
            liveLanguage = LiveLanguageHint.fromWire(dictationPrefs.getString("dictation_live_language", LiveLanguageHint.AUTO.wireName)),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val _liveMeter = MutableStateFlow(LiveMeterState())
    val liveMeter: StateFlow<LiveMeterState> = _liveMeter.asStateFlow()

    private val downloads = DictationDownloads(
        appContext = appContext,
        ioExecutor = ioExecutor,
        _state = _state,
    )
    private val sessions = DictationSessions(
        appContext = appContext,
        ioExecutor = ioExecutor,
        asrExecutor = asrExecutor,
        repository = repository,
        _state = _state,
        activeDownloadingTsttVariant = { downloads.activeDownloadingTsttVariant },
        refreshSessions = { openSessionId -> refreshSessions(openSessionId = openSessionId) },
    )
    private val recording = DictationRecording(
        appContext = appContext,
        ioExecutor = ioExecutor,
        repository = repository,
        recorder = recorder,
        liveCoordinator = liveCoordinator,
        dictationPrefs = dictationPrefs,
        _state = _state,
        _liveMeter = _liveMeter,
        activeDownloadingTsttVariant = { downloads.activeDownloadingTsttVariant },
        transcribeSession = { sessionId -> sessions.transcribeSession(sessionId) },
    )

    fun bindDownloadCallbacks() = downloads.bindDownloadCallbacks()

    fun unbindDownloadCallbacks() = downloads.unbindDownloadCallbacks()

    fun refreshAsrStatus(overrideProgress: String? = null) =
        downloads.refreshAsrStatus(overrideProgress)

    fun selectAsrEngine(choice: DictationAsrChoice) = downloads.selectAsrEngine(choice)

    fun startTsttDownload(
        variant: TsttModelManifest.Variant,
        meteredConfirmed: Boolean,
    ): ModelDownloadManager.StartResult = downloads.startTsttDownload(variant, meteredConfirmed)

    fun startWhistleDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult =
        downloads.startWhistleDownload(meteredConfirmed)

    fun startParakeetV3Download(meteredConfirmed: Boolean): ModelDownloadManager.StartResult =
        downloads.startParakeetV3Download(meteredConfirmed)

    fun cancelParakeetV3Download() = downloads.cancelParakeetV3Download()

    fun removeParakeetV3() = downloads.removeParakeetV3()

    fun startDiarizationDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult =
        downloads.startDiarizationDownload(meteredConfirmed)

    fun cancelDiarizationDownload() = downloads.cancelDiarizationDownload()

    fun removeDiarizationPack() = downloads.removeDiarizationPack()

    fun startNemotronLiveAsrDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult =
        downloads.startNemotronLiveAsrDownload(meteredConfirmed)

    fun cancelNemotronLiveAsrDownload() = downloads.cancelNemotronLiveAsrDownload()

    fun removeNemotronLiveAsr() = downloads.removeNemotronLiveAsr()

    fun startNemotronLiveDiarDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult =
        downloads.startNemotronLiveDiarDownload(meteredConfirmed)

    fun cancelNemotronLiveDiarDownload() = downloads.cancelNemotronLiveDiarDownload()

    fun removeNemotronLiveDiar() = downloads.removeNemotronLiveDiar()

    fun setLiveCaptionsEnabled(enabled: Boolean) = recording.setLiveCaptionsEnabled(enabled)

    fun setLiveLanguage(hint: LiveLanguageHint) = recording.setLiveLanguage(hint)

    fun cancelDownload(kind: ModelDownloadKind) = downloads.cancelDownload(kind)

    fun clearStatus() {
        _state.update { it.copy(statusMessage = null) }
    }

    fun refreshSessions(openSessionId: String? = null, onOpened: (() -> Unit)? = null) {
        ioExecutor.execute {
            try {
                val list = repository.listSessions()
                val bundle = openSessionId?.let { repository.loadBundle(it) }
                val bars = bundle?.let {
                    WavWaveformAndSegmentEngine.extractWaveformBars(File(it.session.wavPath), 72)
                }
                val currentActiveId = _state.value.activeBundle?.session?.id
                val refreshedBundle = bundle ?: currentActiveId
                    ?.takeIf { id -> list.any { it.id == id } }
                    ?.let { repository.loadBundle(it) }
                _state.update { prev ->
                    prev.copy(
                        sessions = list,
                        activeBundle = refreshedBundle,
                        waveformBars = bars ?: prev.waveformBars,
                    )
                }
                if (bundle != null && onOpened != null) onOpened()
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun startRecording(): Boolean = recording.startRecording()

    fun stopAndSaveRecording(onSaved: (sessionId: String) -> Unit) =
        recording.stopAndSaveRecording(onSaved)

    fun discardActiveRecording(onDiscarded: () -> Unit) =
        recording.discardActiveRecording(onDiscarded)

    fun cancelImport() = recording.cancelImport()

    fun importAudioFile(uri: Uri, onImported: (sessionId: String) -> Unit) =
        recording.importAudioFile(uri, onImported)

    fun renameSpeakers(sessionId: String, updated: Map<String, String>) =
        sessions.renameSpeakers(sessionId, updated)

    fun mergeSpeakers(sessionId: String, sourceId: String, targetId: String) =
        sessions.mergeSpeakers(sessionId, sourceId, targetId)

    fun enrollSpeaker(sessionId: String, speaker: SessionSpeakerEntity) =
        sessions.enrollSpeaker(sessionId, speaker)

    fun deleteSession(sessionId: String, onDeleted: () -> Unit) =
        sessions.deleteSession(sessionId, onDeleted)

    fun exportFileAsync(
        bundle: MeetingSessionBundle,
        format: ExportFormat,
        content: String,
        chooserTitle: String,
        onReadyIntent: (Intent) -> Unit,
    ) = sessions.exportFileAsync(bundle, format, content, chooserTitle, onReadyIntent)

    fun transcribeSession(sessionId: String) = sessions.transcribeSession(sessionId)

    fun cancelTranscription() = sessions.cancelTranscription()

    fun prepareChatHandoffAsync(
        bundle: MeetingSessionBundle,
        draftPrompt: String,
        onReadyIntent: (Intent) -> Unit,
    ) = sessions.prepareChatHandoffAsync(bundle, draftPrompt, onReadyIntent)
}
