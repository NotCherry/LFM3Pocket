package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Whistle download task wired to [CactusWhistleModelStore] and manifest pins. */
class CactusWhistleModelDownloadTask(
    private val store: CactusWhistleModelStore,
    private val downloader: CactusWhistleModelDownloader,
) : ModelDownloadTask {
    constructor(context: Context) : this(CactusWhistleModelStore(context))

    internal constructor(store: CactusWhistleModelStore) : this(
        store,
        CactusWhistleModelDownloader(store),
    )

    override fun kind(): ModelDownloadKind = ModelDownloadKind.CACTUS_WHISTLE

    override fun expectedBytes(): Long = EXPECTED_BYTES

    override fun progressFileName(): String = CactusWhistleModelManifest.FILE_NAME

    override fun partialFile(): File = store.partialFile()

    override fun discardPartialOnly() {
        store.discardPartial()
    }

    @Throws(Exception::class)
    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val target = store.modelFile()
        val temp = store.partialFile()
        store.directory().mkdirs()
        downloader.fetchToPartial(temp, progress, cancel)
        cancel?.throwIfCancelled()
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        store.markComplete()
        store.persistDownloadedModelSelection()
        progress?.onDone(target)
        notifyUiDone(target)
    }

    override fun notifyUiDone(modelFile: File) {
        CactusWhistleModelDownloader.notifyUiDone(modelFile)
    }

    override fun notifyUiError(message: String) {
        CactusWhistleModelDownloader.notifyUiError(message)
    }

    override fun notifyUiCancelled() {
        CactusWhistleModelDownloader.notifyUiCancelled()
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) {
        CactusWhistleModelDownloader.notifyUiProgress(name, written, total)
    }

    companion object {
        const val EXPECTED_BYTES: Long = 17_700_000L
    }
}
