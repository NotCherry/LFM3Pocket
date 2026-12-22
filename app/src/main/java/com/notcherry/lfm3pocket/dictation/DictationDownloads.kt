package com.notcherry.lfm3pocket.dictation

import android.content.Context
import com.notcherry.lfm3pocket.CactusWhistleModelDownloader
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.NemotronStreamingAsrDownloadTask
import com.notcherry.lfm3pocket.NemotronStreamingDiarizerDownloadTask
import com.notcherry.lfm3pocket.ParakeetTdtV3DownloadTask
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.RuntimePreferences
import com.notcherry.lfm3pocket.SpeakerDiarizationDownloadTask
import com.notcherry.lfm3pocket.TsttModelDownloader
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.TsttModelStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService

/**
 * ASR model-pack downloads for [DictationSessionController]: download UI
 * callbacks, bind/unbind, status refresh, and start/cancel/remove for the
 * tstt, whistle, Parakeet, diarization, and Nemotron live packs.
 * The shared UI state holder stays in the host controller; this class only
 * owns the tstt variant bookkeeping around an in-flight download.
 */
@Suppress("TooManyFunctions", "ConstructorParameterNaming")
internal class DictationDownloads(
    private val appContext: Context,
    private val ioExecutor: ExecutorService,
    private val _state: MutableStateFlow<DictationSessionController.UiState>,
) {
    @Volatile
    private var previousTsttVariantBeforeDownload: TsttModelManifest.Variant? = null

    @Volatile
    internal var activeDownloadingTsttVariant: TsttModelManifest.Variant? = null
        private set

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
            String.format(Locale.getDefault(), "%s • %.1f / %.1f MB (%d%%)", label, writtenMb, totalMb, pct)
        } else {
            String.format(Locale.getDefault(), "%s • %.1f MB", label, writtenMb)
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
            // Downloading a model is choosing it: make it the Transcribe backend.
            OfflineSttDictationEngine.writeChoice(appContext, DictationAsrChoice.NEMOTRON)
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

    @Suppress("TooGenericExceptionCaught")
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

    @Suppress("TooGenericExceptionCaught")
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

    @Suppress("TooGenericExceptionCaught")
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

    @Suppress("TooGenericExceptionCaught")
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

    fun cancelDownload(kind: ModelDownloadKind) {
        ModelDownloadManager.getInstance(appContext).cancel(kind)
        if (kind == ModelDownloadKind.TSTT) {
            restorePreviousTsttVariantIfReady()
        }
        refreshAsrStatus()
    }
}
