package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Mirage download task wired to [CactusMirageModelStore] and manifest pins. */
@Suppress("TooManyFunctions") // ModelDownloadTask interface surface, mirrors Whistle task.
class CactusMirageModelDownloadTask(
    private val store: CactusMirageModelStore,
    private val downloader: CactusMirageModelDownloader,
) : ModelDownloadTask {
    constructor(context: Context) : this(CactusMirageModelStore(context))

    internal constructor(store: CactusMirageModelStore) : this(
        store,
        CactusMirageModelDownloader(store),
    )

    override fun kind(): ModelDownloadKind = ModelDownloadKind.MIRAGE

    override fun expectedBytes(): Long = EXPECTED_BYTES

    override fun progressFileName(): String = CactusMirageModelManifest.FILE_NAME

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
        downloader.fetchToPartial(temp, adaptProgress(progress), cancel)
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

    private fun adaptProgress(
        progress: CactusWhistleModelDownloader.Progress?,
    ): CactusMirageModelDownloader.Progress? =
        progress?.let { source ->
            object : CactusMirageModelDownloader.Progress {
                override fun onFile(name: String, written: Long, total: Long) {
                    source.onFile(name, written, total)
                }

                override fun onDone(modelFile: File) {
                    source.onDone(modelFile)
                }

                override fun onError(message: String) {
                    source.onError(message)
                }
            }
        }

    override fun notifyUiDone(modelFile: File) {
        CactusMirageModelDownloader.notifyUiDone(modelFile)
    }

    override fun notifyUiError(message: String) {
        CactusMirageModelDownloader.notifyUiError(message)
    }

    override fun notifyUiCancelled() {
        CactusMirageModelDownloader.notifyUiCancelled()
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) {
        CactusMirageModelDownloader.notifyUiProgress(name, written, total)
    }

    companion object {
        const val EXPECTED_BYTES: Long = CactusMirageModelManifest.EXPECTED_BYTES
    }
}
