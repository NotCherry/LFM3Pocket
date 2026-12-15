package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** tstt download task wired to [TsttModelStore] and manifest pins. */
class TsttModelDownloadTask(
    private val store: TsttModelStore,
    private val downloader: TsttModelDownloader,
    variant: TsttModelManifest.Variant?,
) : ModelDownloadTask {
    private val variant: TsttModelManifest.Variant =
        variant ?: TsttModelManifest.Variant.TINY

    constructor(context: Context) : this(
        TsttModelStore(context),
        RuntimePreferences(context).tsttModelVariant(),
    )

    internal constructor(
        store: TsttModelStore,
        variant: TsttModelManifest.Variant?,
    ) : this(store, TsttModelDownloader(store), variant)

    override fun kind(): ModelDownloadKind = ModelDownloadKind.TSTT

    override fun expectedBytes(): Long = variant.expectedBytes

    override fun progressFileName(): String = variant.fileName

    override fun partialFile(): File = store.partialFile(variant)

    override fun discardPartialOnly() {
        store.discardPartial(variant)
    }

    @Throws(Exception::class)
    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val target = store.modelFile(variant)
        val temp = store.partialFile(variant)
        store.directory().mkdirs()
        downloader.fetchToPartial(variant, temp, progress, cancel)
        cancel?.throwIfCancelled()
        TsttBridge.resetLoadedModel()
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        store.markComplete(variant)
        store.persistDownloadedModelSelection(variant)
        progress?.onDone(target)
        notifyUiDone(target)
    }

    override fun notifyUiDone(modelFile: File) {
        TsttModelDownloader.notifyUiDone(modelFile)
    }

    override fun notifyUiError(message: String) {
        TsttModelDownloader.notifyUiError(message)
    }

    override fun notifyUiCancelled() {
        TsttModelDownloader.notifyUiCancelled()
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) {
        TsttModelDownloader.notifyUiProgress(name, written, total)
    }
}
