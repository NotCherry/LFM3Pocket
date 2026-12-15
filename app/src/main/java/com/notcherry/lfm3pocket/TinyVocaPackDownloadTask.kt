package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Managed download task for the optional English tiny-voca TTS pack. */
class TinyVocaPackDownloadTask(
    private val store: TinyVocaPackStore,
    private val downloader: TinyVocaPackDownloader,
) : ModelDownloadTask {
    constructor(context: Context) : this(TinyVocaPackStore(context))

    internal constructor(store: TinyVocaPackStore) : this(
        store,
        TinyVocaPackDownloader(store),
    )

    override fun kind(): ModelDownloadKind = ModelDownloadKind.TINY_VOCA

    override fun expectedBytes(): Long = EXPECTED_BYTES

    override fun progressFileName(): String = "tiny-voca"

    override fun partialFile(): File = store.stagingDir()

    override fun discardPartialOnly() {
        store.discardStaging()
    }

    @Throws(Exception::class)
    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val staging = store.stagingDir()
        store.discardStaging()
        staging.mkdirs()
        downloader.downloadToStaging(staging, progress, cancel)
        cancel?.throwIfCancelled()
        promoteStagingToRoot(staging, store.root())
        store.markComplete()
        store.discardStaging()
        TinyVocaPhonemizerBridge.ensureLoaded(store.phonemizerDir())
        val model = store.onnxModel()
        progress?.onDone(model)
        notifyUiDone(model)
    }

    override fun notifyUiDone(modelFile: File) {
        TinyVocaPackDownloader.notifyUiDone()
    }

    override fun notifyUiError(message: String) {
        TinyVocaPackDownloader.notifyUiError(message)
    }

    override fun notifyUiCancelled() {
        TinyVocaPackDownloader.notifyUiCancelled()
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) {
        TinyVocaPackDownloader.notifyUiProgress(name, written, total)
    }

    companion object {
        const val EXPECTED_BYTES: Long = 28_000_000L

        @JvmStatic
        @JvmName("promoteStagingToRoot")
        @Throws(IOException::class)
        @Suppress("SwallowedException")
        internal fun promoteStagingToRoot(stagingDir: File, rootDir: File) {
            rootDir.mkdirs()
            for (relative in TinyVocaPackManifest.expectedSha256().keys) {
                val src = File(stagingDir, relative)
                if (!src.isFile) {
                    throw IOException("Missing staged file: $relative")
                }
                val dst = File(rootDir, relative)
                val parent = dst.parentFile
                parent?.mkdirs()
                try {
                    Files.move(
                        src.toPath(),
                        dst.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (fallback: AtomicMoveNotSupportedException) {
                    Files.move(
                        src.toPath(),
                        dst.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }
    }
}
