package com.notcherry.lfm3pocket

import java.io.File

/** Per-model download contract executed by [ModelDownloadCoordinator]. */
interface ModelDownloadTask {
    fun kind(): ModelDownloadKind

    fun expectedBytes(): Long

    fun progressFileName(): String

    fun partialFile(): File

    fun discardPartialOnly()

    /**
     * Runs the download into [partialFile], verifies integrity, atomically publishes the
     * model, and selects it in preferences when appropriate.
     */
    @Throws(Exception::class)
    fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    )

    fun notifyUiDone(modelFile: File)

    fun notifyUiError(message: String)

    fun notifyUiCancelled()

    fun notifyUiProgress(name: String, written: Long, total: Long)
}
