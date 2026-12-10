package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.notcherry.lfm3pocket.CactusWhistleModelDownloader
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.MeetingSessionEntity
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.NemotronStreamingAsrDownloadTask
import com.notcherry.lfm3pocket.NemotronStreamingDiarizerDownloadTask
import com.notcherry.lfm3pocket.ParakeetTdtV3DownloadTask
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.RuntimePreferences
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.SpeakerDiarizationDownloadTask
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
        val isImporting: Boolean = false,
        val isTranscribing: Boolean = false,
        val asrStatus: DictationAsrStatus = DictationAsrStatus(),
        val liveElapsedMs: Long = 0L,
        val liveSpeechActive: Boolean = false,
        val liveBars: List<Float> = List(56) { 0.08f },
        val liveCaptionsEnabled: Boolean = true,
        val liveLanguage: LiveLanguageHint = LiveLanguageHint.AUTO,
        val liveSnapshot: LiveTranscriptSnapshot = LiveTranscriptSnapshot(),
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
                liveElapsedMs == other.liveElapsedMs &&
                liveSpeechActive == other.liveSpeechActive &&
                liveBars == other.liveBars &&
                liveCaptionsEnabled == other.liveCaptionsEnabled &&
                liveLanguage == other.liveLanguage &&
                liveSnapshot == other.liveSnapshot &&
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
            result = 31 * result + liveElapsedMs.hashCode()
            result = 31 * result + liveSpeechActive.hashCode()
            result = 31 * result + liveBars.hashCode()
            result = 31 * result + liveCaptionsEnabled.hashCode()
            result = 31 * result + liveLanguage.hashCode()
            result = 31 * result + liveSnapshot.hashCode()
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

    private val parakeetDownloadCallbacks = object : CactusWhistleModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        parakeetV3Downloading = true,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            if (OfflineSttDictationEngine.readChoice(appContext) == DictationAsrChoice.AUTO) {
                OfflineSttDictationEngine.writeChoice(appContext, DictationAsrChoice.PARAKEET_V3)
            }
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_asr_download_done),
                )
            }
        }

        override fun onError(message: String) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = message,
                )
            }
        }

        override fun onCancelled() {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    private val diarizationDownloadCallbacks = object : CactusWhistleModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        diarizationDownloading = true,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_diarization_download_done),
                )
            }
        }

        override fun onError(message: String) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = message,
                )
            }
        }

        override fun onCancelled() {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    private val nemotronLiveAsrDownloadCallbacks = object : CactusWhistleModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        nemotronLiveAsrDownloading = true,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_live_asr_download_done),
                )
            }
        }

        override fun onError(message: String) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update { it.copy(asrStatus = updatedStatus, statusMessage = message) }
        }

        override fun onCancelled() {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    private val nemotronLiveDiarDownloadCallbacks = object : CactusWhistleModelDownloader.UiCallbacks {
        override fun onProgress(name: String, written: Long, total: Long) {
            val label = formatDownloadProgress(name, written, total)
            _state.update { prev ->
                prev.copy(
                    asrStatus = prev.asrStatus.copy(
                        nemotronLiveDiarDownloading = true,
                        downloadProgressText = label,
                    ),
                )
            }
        }

        override fun onDone(modelFile: File) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_live_diar_download_done),
                )
            }
        }

        override fun onError(message: String) {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update { it.copy(asrStatus = updatedStatus, statusMessage = message) }
        }

        override fun onCancelled() {
            val updatedStatus = OfflineSttDictationEngine.inspectStatus(appContext, null, activeDownloadingTsttVariant)
            _state.update {
                it.copy(
                    asrStatus = updatedStatus,
                    statusMessage = appContext.getString(R.string.dictation_asr_download_cancelled),
                )
            }
        }
    }

    fun bindDownloadCallbacks() {
        TsttModelDownloader.bindUi(tsttDownloadCallbacks)
        CactusWhistleModelDownloader.bindUi(whistleDownloadCallbacks)
        ParakeetTdtV3DownloadTask.bindUi(parakeetDownloadCallbacks)
        SpeakerDiarizationDownloadTask.bindUi(diarizationDownloadCallbacks)
        NemotronStreamingAsrDownloadTask.bindUi(nemotronLiveAsrDownloadCallbacks)
        NemotronStreamingDiarizerDownloadTask.bindUi(nemotronLiveDiarDownloadCallbacks)
        refreshAsrStatus()
    }

    fun unbindDownloadCallbacks() {
        TsttModelDownloader.unbindUi(tsttDownloadCallbacks)
        CactusWhistleModelDownloader.unbindUi(whistleDownloadCallbacks)
        ParakeetTdtV3DownloadTask.unbindUi(parakeetDownloadCallbacks)
        SpeakerDiarizationDownloadTask.unbindUi(diarizationDownloadCallbacks)
        NemotronStreamingAsrDownloadTask.unbindUi(nemotronLiveAsrDownloadCallbacks)
        NemotronStreamingDiarizerDownloadTask.unbindUi(nemotronLiveDiarDownloadCallbacks)
    }

    fun refreshAsrStatus(overrideProgress: String? = null) {
        ioExecutor.execute {
            try {
                val status = OfflineSttDictationEngine.inspectStatus(
                    appContext,
                    overrideProgress ?: _state.value.asrStatus.downloadProgressText,
                    activeDownloadingTsttVariant,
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

    fun startParakeetV3Download(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        val result = ModelDownloadManager.getInstance(appContext).startParakeetV3(meteredConfirmed)
        refreshAsrStatus()
        return result
    }

    fun cancelParakeetV3Download() {
        cancelDownload(ModelDownloadKind.PARAKEET_V3)
    }

    fun removeParakeetV3() {
        if (ParakeetTdtV3DownloadTask.isDownloading()) {
            cancelDownload(ModelDownloadKind.PARAKEET_V3)
            return
        }
        ioExecutor.execute {
            try {
                if (ParakeetTdtV3DownloadTask.isDownloading()) return@execute
                ParakeetTdtV3Store(appContext).clear()
                refreshAsrStatus(null)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun startDiarizationDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        val result = ModelDownloadManager.getInstance(appContext).startSpeakerDiarization(meteredConfirmed)
        refreshAsrStatus()
        return result
    }

    fun cancelDiarizationDownload() {
        cancelDownload(ModelDownloadKind.SPEAKER_DIARIZATION)
    }

    fun removeDiarizationPack() {
        if (SpeakerDiarizationDownloadTask.isDownloading()) {
            cancelDownload(ModelDownloadKind.SPEAKER_DIARIZATION)
            return
        }
        ioExecutor.execute {
            try {
                if (SpeakerDiarizationDownloadTask.isDownloading()) return@execute
                SpeakerDiarizationStore(appContext).clear()
                refreshAsrStatus(null)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun startNemotronLiveAsrDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        val result = ModelDownloadManager.getInstance(appContext).startNemotronStreamingAsr(meteredConfirmed)
        refreshAsrStatus()
        return result
    }

    fun cancelNemotronLiveAsrDownload() {
        cancelDownload(ModelDownloadKind.NEMOTRON_STREAMING_ASR)
    }

    fun removeNemotronLiveAsr() {
        if (NemotronStreamingAsrDownloadTask.isDownloading()) {
            cancelDownload(ModelDownloadKind.NEMOTRON_STREAMING_ASR)
            return
        }
        ioExecutor.execute {
            try {
                if (NemotronStreamingAsrDownloadTask.isDownloading()) return@execute
                VerifiedOnnxPackStore.forNemotronStreamingAsr(appContext).clear()
                refreshAsrStatus(null)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun startNemotronLiveDiarDownload(meteredConfirmed: Boolean): ModelDownloadManager.StartResult {
        val result = ModelDownloadManager.getInstance(appContext).startNemotronStreamingDiar(meteredConfirmed)
        refreshAsrStatus()
        return result
    }

    fun cancelNemotronLiveDiarDownload() {
        cancelDownload(ModelDownloadKind.NEMOTRON_STREAMING_DIAR)
    }

    fun removeNemotronLiveDiar() {
        if (NemotronStreamingDiarizerDownloadTask.isDownloading()) {
            cancelDownload(ModelDownloadKind.NEMOTRON_STREAMING_DIAR)
            return
        }
        ioExecutor.execute {
            try {
                if (NemotronStreamingDiarizerDownloadTask.isDownloading()) return@execute
                VerifiedOnnxPackStore.forNemotronStreamingDiarizer(appContext).clear()
                refreshAsrStatus(null)
            } catch (t: Throwable) {
                _state.update { it.copy(statusMessage = t.message) }
            }
        }
    }

    fun setLiveCaptionsEnabled(enabled: Boolean) {
        dictationPrefs.edit().putBoolean("dictation_live_captions_enabled", enabled).apply()
        _state.update { it.copy(liveCaptionsEnabled = enabled) }
    }

    fun setLiveLanguage(hint: LiveLanguageHint) {
        dictationPrefs.edit().putString("dictation_live_language", hint.wireName).apply()
        _state.update { it.copy(liveLanguage = hint) }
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
        if (recorder.isRecording() || _state.value.isSaving || _state.value.isImporting) return false
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val wavFile = File(File(appContext.filesDir, "dictation/recordings"), "rec_$stamp.wav")
        activeRecordingFile = wavFile
        DictationRecordingService.start(appContext)
        val snapshot = _state.value
        _state.update {
            it.copy(
                liveElapsedMs = 0L,
                liveSpeechActive = false,
                liveBars = List(56) { 0.08f },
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
                        activeDownloadingTsttVariant,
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
            activeDownloadingTsttVariant,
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
                                    activeDownloadingTsttVariant,
                                ),
                                statusMessage = if (analyzed.diarizationWarning != null) {
                                    appContext.getString(R.string.dictation_diarization_fallback_notice)
                                } else {
                                    null
                                },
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
