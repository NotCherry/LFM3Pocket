package com.notcherry.lfm3pocket

import android.content.Context
import com.notcherry.lfm3pocket.dictation.NemotronStreamingAsrManifest
import com.notcherry.lfm3pocket.dictation.VerifiedOnnxPackStore
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** ADR 0022 managed download task for NVIDIA Nemotron 3.5 ASR Streaming 0.6B INT8 (560 ms). */
class NemotronStreamingAsrDownloadTask(
    private val store: VerifiedOnnxPackStore,
) : ModelDownloadTask {
    constructor(context: Context) : this(VerifiedOnnxPackStore.forNemotronStreamingAsr(context))

    companion object {
        @Volatile
        private var uiCallbacks: CactusWhistleModelDownloader.UiCallbacks? = null

        fun bindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) { uiCallbacks = callbacks }
        fun unbindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) {
            if (uiCallbacks === callbacks) uiCallbacks = null
        }
        fun isDownloading(): Boolean =
            ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.NEMOTRON_STREAMING_ASR)

        internal fun notifyUiProgress(name: String, written: Long, total: Long) { uiCallbacks?.onProgress(name, written, total) }
        internal fun notifyUiDone(file: File) { uiCallbacks?.onDone(file) }
        internal fun notifyUiError(message: String) { uiCallbacks?.onError(message) }
        internal fun notifyUiCancelled() { uiCallbacks?.onCancelled() }
    }

    override fun kind(): ModelDownloadKind = ModelDownloadKind.NEMOTRON_STREAMING_ASR
    override fun expectedBytes(): Long = store.remainingDownloadBytes()
    override fun progressFileName(): String = NemotronStreamingAsrManifest.ENCODER.fileName
    override fun partialFile(): File = store.partialFor(NemotronStreamingAsrManifest.ENCODER.fileName)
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
            val enc = store.fileFor(NemotronStreamingAsrManifest.ENCODER.fileName)
            progress?.onDone(enc)
            notifyUiDone(enc)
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
