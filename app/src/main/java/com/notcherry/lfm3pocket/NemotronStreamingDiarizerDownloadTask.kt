package com.notcherry.lfm3pocket

import android.content.Context
import com.notcherry.lfm3pocket.dictation.NemotronStreamingDiarizerManifest
import com.notcherry.lfm3pocket.dictation.VerifiedOnnxPackStore
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** ADR 0022 managed download task for NVIDIA Nemotron-3-Diarization INT8 (8-speaker live streaming). */
class NemotronStreamingDiarizerDownloadTask(
    private val store: VerifiedOnnxPackStore,
) : ModelDownloadTask {
    constructor(context: Context) : this(VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context))

    companion object {
        @Volatile
        private var uiCallbacks: CactusWhistleModelDownloader.UiCallbacks? = null

        fun bindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) { uiCallbacks = callbacks }
        fun unbindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) {
            if (uiCallbacks === callbacks) uiCallbacks = null
        }
        fun isDownloading(): Boolean =
            ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.NEMOTRON_STREAMING_DIAR)

        internal fun notifyUiProgress(name: String, written: Long, total: Long) { uiCallbacks?.onProgress(name, written, total) }
        internal fun notifyUiDone(file: File) { uiCallbacks?.onDone(file) }
        internal fun notifyUiError(message: String) { uiCallbacks?.onError(message) }
        internal fun notifyUiCancelled() { uiCallbacks?.onCancelled() }
    }

    override fun kind(): ModelDownloadKind = ModelDownloadKind.NEMOTRON_STREAMING_DIAR
    override fun expectedBytes(): Long = store.remainingDownloadBytes()
    override fun progressFileName(): String = NemotronStreamingDiarizerManifest.MODEL.fileName
    override fun partialFile(): File = store.partialFor(NemotronStreamingDiarizerManifest.MODEL.fileName)
    override fun discardPartialOnly() { store.discardPartials() }

    override fun execute(progress: CactusWhistleModelDownloader.Progress?, cancel: ModelDownloadCancelToken?) {
        val cancelledFlag = AtomicBoolean(false)
        try {
            store.downloadAll(
                cancelled = cancelledFlag,
                checkCancelled = {
                    if (cancel != null && cancel.isCancelled) {
                        cancelledFlag.set(true)
                        cancel.throwIfCancelled()
                    }
                },
            ) { downloaded, total, fileName ->
                progress?.onFile(fileName, downloaded, total)
                notifyUiProgress(fileName, downloaded, total)
            }
            cancel?.throwIfCancelled()
            val model = store.fileFor(NemotronStreamingDiarizerManifest.MODEL.fileName)
            progress?.onDone(model)
            notifyUiDone(model)
        } catch (e: ModelDownloadCancelledException) {
            store.discardPartials()
            throw e
        } catch (e: CancellationException) {
            store.discardPartials()
            throw ModelDownloadCancelledException()
        }
    }

    override fun notifyUiDone(modelFile: File) = Companion.notifyUiDone(modelFile)
    override fun notifyUiError(message: String) = Companion.notifyUiError(message)
    override fun notifyUiCancelled() = Companion.notifyUiCancelled()
    override fun notifyUiProgress(name: String, written: Long, total: Long) = Companion.notifyUiProgress(name, written, total)
}
