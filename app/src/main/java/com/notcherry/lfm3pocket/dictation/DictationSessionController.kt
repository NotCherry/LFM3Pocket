package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.content.Intent
import com.notcherry.lfm3pocket.CactusWhistleModelDownloader
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.MeetingSessionEntity
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.RuntimePreferences
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.TsttModelDownloader
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.TsttModelStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped dictation session controller.
 *
 * Owns [DictationAudioRecorder], the microphone [DictationRecordingService], and a
 * dedicated `hanami-dictation-io` executor (never `ModelRuntime.worker()`).
 * Recording, WAV checkpointing, DB writes, and file exports survive screen rotation,
 * backgrounding, and leaving `DictationScreen`.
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

    data class UiState(
        val sessions: List<MeetingSessionEntity> = emptyList(),
        val activeBundle: MeetingSessionBundle? = null,
        val waveformBars: FloatArray = FloatArray(72) { 0.14f },
        val isRecording: Boolean = false,
        val isSaving: Boolean = false,
        val isTranscribing: Boolean = false,
        val asrStatus: DictationAsrStatus = DictationAsrStatus(),
        val liveElapsedMs: Long = 0L,
        val liveSpeechActive: Boolean = false,
        val liveBars: List<Float> = List(56) { 0.08f },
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
                isTranscribing == other.isTranscribing &&
                asrStatus == other.asrStatus &&
                liveElapsedMs == other.liveElapsedMs &&
                liveSpeechActive == other.liveSpeechActive &&
                liveBars == other.liveBars &&
                statusMessage == other.statusMessage
        }

        override fun hashCode(): Int {
            var result = sessions.hashCode()
            result = 31 * result + (activeBundle?.hashCode() ?: 0)
            result = 31 * result + waveformBars.contentHashCode()
            result = 31 * result + isRecording.hashCode()
            result = 31 * result + isSaving.hashCode()
            result = 31 * result + isTranscribing.hashCode()
            result = 31 * result + asrStatus.hashCode()
            result = 31 * result + liveElapsedMs.hashCode()
            result = 31 * result + liveSpeechActive.hashCode()
            result = 31 * result + liveBars.hashCode()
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
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    @Volatile
    private var activeRecordingFile: File? = null

    @Volatile
    private var transcribeCancel: AtomicBoolean? = null

    @Volatile
    private var previousTsttVariantBeforeDownload: TsttModelManifest.Variant? = null

    @Volatile
    private var activeDownloadingTsttVariant: TsttModelManifest.Variant? = null

    private fun restorePreviousTsttVariantIfReady() {
        val prev = previousTsttVariantBeforeDownload
        previousTsttVariantBeforeDownload = null
        activeDownloadingTsttVariant = null
        if (prev != null && TsttModelStore(appContext).isReady(prev)) {
            RuntimePreferences(appContext).setTsttModelVariant(prev)
        }
    }

    private fun formatDownloadProgress(name: String?, written: Long, total: Long): String {
        val label = name?.takeIf { it.isNotBlank() } ?: "model"
        val writtenMb = written / (1024.0 * 1024.0)
        return if (total > 0L) {
            val totalMb = total / (1024.0 * 1024.0)
            val pct = ((written * 100L) / total).coerceIn(0L, 100L)
            String.format(Locale.US, "%s • %.1f / %.1f MB (%d%%)", label, writtenMb, totalMb, pct)
        } else {
            String.format(Locale.US, "%s • %.1f MB", label, writtenMb)
        }
    }

    private val tsttDownloadCallbacks = object : TsttModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        tsttDownloading = true,
                        downloadingTsttVariant = activeDownloadingTsttVariant ?: prev.asrStatus.downloadingTsttVariant,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            previousTsttVariantBeforeDownload = null
            activeDownloadingTsttVariant = null
            OfflineSttDictationEngine.writeChoice(appContext, DictationAsrChoice.TSTT)
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = appContext.getString(R.string.dictation_asr_download_done),
                )
            }
        }

        override fun onError(message: String) {
            restorePreviousTsttVariantIfReady()
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = message,
                )
            }
        }

        override fun onCancelled() {
            restorePreviousTsttVariantIfReady()
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    private val whistleDownloadCallbacks = object : CactusWhistleModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        whistleDownloading = true,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            OfflineSttDictationEngine.writeChoice(appContext, DictationAsrChoice.WHISTLE)
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = appContext.getString(R.string.dictation_asr_download_done),
                )
            }
        }

        override fun onError(message: String) {
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = message,
                )
            }
        }

        override fun onCancelled() {
            _state.update {
                it.copy(
                    asrStatus = OfflineSttDictationEngine.inspectStatus(appContext, null),
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    fun bindDownloadCallbacks() {
        TsttModelDownloader.bindUi(tsttDownloadCallbacks)
        CactusWhistleModelDownloader.bindUi(whistleDownloadCallbacks)
        refreshAsrStatus()
    }

    fun unbindDownloadCallbacks() {
        TsttModelDownloader.unbindUi(tsttDownloadCallbacks)
        CactusWhistleModelDownloader.unbindUi(whistleDownloadCallbacks)
    }

    fun refreshAsrStatus(overrideProgress: String? = null) {
        ioExecutor.execute {
            try {
                val status = OfflineSttDictationEngine.inspectStatus(
                    appContext,
                    overrideProgress ?: _state.value.asrStatus.downloadProgressText,
                    activeDownloadingTsttVariant,
                    parakeetV3Downloading = parakeetDownloadCancel != null,
                )
                _state.update { it.copy(asrStatus = status) }
            } catch (_: Throwable) {
            }
        }
    }

    fun selectAsrEngine(choice: DictationAsrChoice) {
        OfflineSttDictationEngine.writeChoice(appContext, choice)
        refreshAsrStatus()
    }

    fun startTsttDownload(
        variant: TsttModelManifest.Variant,
        meteredConfirmed: Boolean,
    ): ModelDownloadManager.StartResult {
        val prefs = RuntimePreferences(appContext)
        val prev = prefs.tsttModelVariant()
        previousTsttVariantBeforeDownload = prev
        activeDownloadingTsttVariant = variant
        prefs.setTsttModelVariant(variant)
        val result = ModelDownloadManager.getInstance(appContext).startTstt(meteredConfirmed)
        if (result != ModelDownloadManager.StartResult.STARTED &&
            result != ModelDownloadManager.StartResult.ALREADY_RUNNING
        ) {
            restorePreviousTsttVariantIfReady()
        }
        refreshAsrStatus()
        return result
    }

    fun startWhistleDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        val result = ModelDownloadManager.getInstance(appContext).startWhistle(meteredConfirmed)
        refreshAsrStatus()
        return result
    }

    @Volatile
    private var parakeetDownloadCancel: AtomicBoolean? = null

    private val parakeetDownloadExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hanami-parakeet-dl").apply { isDaemon = true }
    }

    fun startParakeetV3Download(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        if (parakeetDownloadCancel != null) return ModelDownloadManager.StartResult.ALREADY_RUNNING
        val store = ParakeetTdtV3Store(appContext)
        if (!store.hasSufficientFreeSpace()) {
            return ModelDownloadManager.StartResult.INSUFFICIENT_SPACE
        }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        if (!meteredConfirmed && cm != null && cm.isActiveNetworkMetered) {
            return ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION
        }
        val cancelFlag = AtomicBoolean(false)
        parakeetDownloadCancel = cancelFlag
        refreshAsrStatus(appContext.getString(R.string.dictation_asr_download_started))
        parakeetDownloadExecutor.execute {
            try {
                store.downloadAll(cancelFlag) { downloaded, total, fileName ->
                    val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    val mbDone = downloaded / (1024L * 1024L)
                    val mbTotal = total / (1024L * 1024L)
                    val progress = "$fileName: $pct% ($mbDone / $mbTotal MB)"
                    _state.update { prev ->
                        prev.copy(
                            asrStatus = OfflineSttDictationEngine.inspectStatus(
                                appContext,
                                progress,
                                activeDownloadingTsttVariant,
                                parakeetV3Downloading = true,
                            ),
                        )
                    }
                }
                OfflineSttDictationEngine.writeChoice(appContext, DictationAsrChoice.PARAKEET_V3)
                parakeetDownloadCancel = null
                _state.update { prev ->
                    prev.copy(
                        asrStatus = OfflineSttDictationEngine.inspectStatus(
                            appContext,
                            null,
                            activeDownloadingTsttVariant,
                            parakeetV3Downloading = false,
                        ),
                        statusMessage = appContext.getString(R.string.dictation_asr_download_done),
                    )
                }
            } catch (_: java.util.concurrent.CancellationException) {
                parakeetDownloadCancel = null
                _state.update { prev ->
                    prev.copy(
                        asrStatus = OfflineSttDictationEngine.inspectStatus(
                            appContext,
                            null,
                            activeDownloadingTsttVariant,
                            parakeetV3Downloading = false,
                        ),
                        statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                    )
                }
            } catch (t: Throwable) {
                parakeetDownloadCancel = null
                _state.update { prev ->
                    prev.copy(
                        asrStatus = OfflineSttDictationEngine.inspectStatus(
                            appContext,
                            null,
                            activeDownloadingTsttVariant,
                            parakeetV3Downloading = false,
                        ),
                        statusMessage = t.message
                            ?: appContext.getString(R.string.dictation_asr_download_failed),
                    )
                }
            }
        }
        return ModelDownloadManager.StartResult.STARTED
    }

    fun cancelParakeetV3Download() {
        parakeetDownloadCancel?.set(true)
    }

    fun removeParakeetV3() {
        cancelParakeetV3Download()
        ioExecutor.execute {
            try {
                ParakeetTdtV3Store(appContext).clear()
                refreshAsrStatus(null)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun cancelDownload(kind: ModelDownloadKind) {
        ModelDownloadManager.getInstance(appContext).cancel(kind)
        if (kind == ModelDownloadKind.TSTT) {
            restorePreviousTsttVariantIfReady()
        }
        refreshAsrStatus()
    }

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
                _state.update { prev ->
                    prev.copy(
                        sessions = list,
                        activeBundle = bundle ?: prev.activeBundle?.let { existing ->
                            if (list.any { it.id == existing.session.id }) {
                                repository.loadBundle(existing.session.id)
                            } else {
                                null
                            }
                        },
                        waveformBars = bars ?: prev.waveformBars,
                    )
                }
                if (bundle != null && onOpened != null) onOpened()
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun startRecording(): Boolean {
        if (recorder.isRecording() || _state.value.isSaving) return false
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val wavFile = File(File(appContext.filesDir, "dictation/recordings"), "rec_$stamp.wav")
        activeRecordingFile = wavFile
        DictationRecordingService.start(appContext)
        _state.update {
            it.copy(
                liveElapsedMs = 0L,
                liveSpeechActive = false,
                liveBars = List(56) { 0.08f },
                statusMessage = null,
            )
        }
        val started = recorder.start(
            outputFile = wavFile,
            onLevel = { rms, elapsed, speech ->
                _state.update { prev ->
                    val nextBars = if (prev.liveBars.size >= 56) {
                        prev.liveBars.drop(1) + rms
                    } else {
                        prev.liveBars + rms
                    }
                    prev.copy(
                        liveElapsedMs = elapsed,
                        liveSpeechActive = speech,
                        liveBars = nextBars,
                    )
                }
            },
            onError = { err ->
                DictationRecordingService.stop(appContext)
                _state.update {
                    it.copy(
                        isRecording = false,
                        statusMessage = appContext.getString(R.string.dictation_recording_error, err),
                    )
                }
            },
        )
        if (started) {
            _state.update { it.copy(isRecording = true) }
        } else {
            DictationRecordingService.stop(appContext)
            activeRecordingFile = null
        }
        return started
    }

    fun stopAndSaveRecording(onSaved: (sessionId: String) -> Unit) {
        if (!recorder.isRecording() && !_state.value.isRecording) return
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
                DictationRecordingService.stop(appContext)
                activeRecordingFile = null
                if (result == null || !result.wavFile.isFile) {
                    _state.update {
                        it.copy(
                            isSaving = false,
                            statusMessage = appContext.getString(R.string.dictation_recording_empty),
                        )
                    }
                    return@execute
                }
                val enrolled = MeetingTranscriptDatabase.get(appContext).dao()
                    .listEnrolledSpeakers()
                    .map {
                        EnrolledVoiceprint(
                            profileId = it.id,
                            displayName = it.displayName,
                            embedding = MeetingTranscriptDatabase.bytesToFloatArray(it.embeddingBlob),
                        )
                    }
                // Save-first (ADR 0063): persist WAV + RECORDED session immediately so a long ASR
                // pass or background process kill can never lose the user's recording.
                val analyzed = WavWaveformAndSegmentEngine.transcribeAndDiarize(
                    wavFile = result.wavFile,
                    enrolledProfiles = enrolled,
                    defaultSpeakerName = appContext.getString(R.string.dictation_default_speaker_name, 1),
                    segmentLabelFormatter = { idx ->
                        appContext.getString(R.string.dictation_audio_segment_label, idx)
                    },
                )
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                val title = appContext.getString(R.string.dictation_default_session_title, stamp)
                val id = repository.saveSession(
                    title = title,
                    durationMs = result.durationMs,
                    wavPath = result.wavFile.absolutePath,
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
                val bars = WavWaveformAndSegmentEngine.extractWaveformBars(result.wavFile, 72)
                val asrStatus = OfflineSttDictationEngine.inspectStatus(
                    appContext,
                    _state.value.asrStatus.downloadProgressText,
                    activeDownloadingTsttVariant,
                )
                _state.update {
                    it.copy(
                        isSaving = false,
                        sessions = list,
                        activeBundle = bundle,
                        waveformBars = bars,
                        asrStatus = asrStatus,
                        statusMessage = null,
                    )
                }
                onSaved(id)
                if (asrStatus.hasReadyBackend) {
                    transcribeSession(id)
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
        _state.update { it.copy(isRecording = false, isSaving = false, statusMessage = null) }
        ioExecutor.execute {
            try {
                val fileToDelete = activeRecordingFile
                recorder.stop()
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

    fun renameSpeakers(sessionId: String, updated: Map<String, String>) {
        ioExecutor.execute {
            try {
                updated.forEach { (id, name) -> repository.renameSpeaker(sessionId, id, name) }
                refreshSessions(openSessionId = sessionId)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun mergeSpeakers(sessionId: String, sourceId: String, targetId: String) {
        ioExecutor.execute {
            try {
                repository.mergeSpeakers(sessionId, sourceId, targetId)
                refreshSessions(openSessionId = sessionId)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun enrollSpeaker(sessionId: String, speaker: SessionSpeakerEntity) {
        ioExecutor.execute {
            try {
                val ok = repository.enrollSpeaker(sessionId, speaker)
                if (!ok) {
                    _state.update {
                        it.copy(statusMessage = appContext.getString(R.string.dictation_enroll_requires_embedding))
                    }
                } else {
                    refreshSessions(openSessionId = sessionId)
                }
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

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
                val outcome = OfflineSttDictationEngine(appContext, cancel).transcribeOffline(
                    wavFile = wavFile,
                    defaultSpeakerName = appContext.getString(R.string.dictation_default_speaker_name, 1),
                    existingTurns = bundle.alignedTurns(),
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
                            defaultSpeakerFormatter = { idx ->
                                appContext.getString(R.string.dictation_default_speaker_name, idx)
                            },
                            centroids = analyzed.centroids,
                            languageHint = analyzed.languageHint,
                            status = "TRANSCRIBED",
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
                                    activeDownloadingTsttVariant,
                                ),
                                statusMessage = null,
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

    fun cancelTranscription() {
        transcribeCancel?.set(true)
    }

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
