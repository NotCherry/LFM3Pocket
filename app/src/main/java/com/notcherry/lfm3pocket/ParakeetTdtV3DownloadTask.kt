package com.notcherry.lfm3pocket

import android.content.Context
import com.notcherry.lfm3pocket.dictation.ParakeetTdtV3Manifest
import com.notcherry.lfm3pocket.dictation.ParakeetTdtV3Store
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ADR 0022 managed download task for the optional Parakeet TDT 0.6B v3 INT8
 * multilingual ASR pack (Polish + 24 other European languages; ADR 0065).
 *
 * Runs under [ModelDownloadManager] (UIDT on API 34+, WorkManager + dataSync
 * foreground service notification with shade cancellation on API 26–33).
 */
class ParakeetTdtV3DownloadTask(
    private val store: ParakeetTdtV3Store,
) : ModelDownloadTask {
    constructor(context: Context) : this(ParakeetTdtV3Store(context))

    companion object {
        @Volatile
        private var uiCallbacks: CactusWhistleModelDownloader.UiCallbacks? = null

        fun bindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) {
            uiCallbacks = callbacks
        }

        fun unbindUi(callbacks: CactusWhistleModelDownloader.UiCallbacks?) {
            if (uiCallbacks === callbacks) uiCallbacks = null
        }

        fun isDownloading(): Boolean =
            ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.PARAKEET_V3)

        internal fun notifyUiProgress(name: String, written: Long, total: Long) {
            uiCallbacks?.onProgress(name, written, total)
        }

        internal fun notifyUiDone(file: File) {
            uiCallbacks?.onDone(file)
        }

        internal fun notifyUiError(message: String) {
            uiCallbacks?.onError(message)
        }

        internal fun notifyUiCancelled() {
            uiCallbacks?.onCancelled()
        }
    }

    override fun kind(): ModelDownloadKind = ModelDownloadKind.PARAKEET_V3

    override fun expectedBytes(): Long = store.remainingDownloadBytes()

    override fun progressFileName(): String = ParakeetTdtV3Manifest.ENCODER.fileName

    override fun partialFile(): File = store.partialFor(ParakeetTdtV3Manifest.ENCODER)

    override fun discardPartialOnly() {
        store.discardPartials()
    }

    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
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
            val markerOrEncoder = store.encoderFile()
            progress?.onDone(markerOrEncoder)
            notifyUiDone(markerOrEncoder)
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

    override fun notifyUiProgress(name: String, written: Long, total: Long) =
        Companion.notifyUiProgress(name, written, total)
}
