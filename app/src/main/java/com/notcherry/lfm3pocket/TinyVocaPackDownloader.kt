package com.notcherry.lfm3pocket

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.LongSupplier

/** Downloads the English tiny-voca ONNX pack from Hugging Face on explicit user action. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
class TinyVocaPackDownloader(
    private val store: TinyVocaPackStore,
    private val fetcher: FileFetcher,
    private val clock: LongSupplier,
) {
    interface Progress {
        fun onFile(path: String, written: Long, total: Long)
        fun onDone()
        fun onError(message: String)
    }

    /** UI callbacks for an active Activity; not held across recreation beyond the current instance. */
    interface UiCallbacks {
        fun onProgress(name: String, written: Long, total: Long)
        fun onDone()
        fun onError(message: String)
        fun onCancelled()
    }

    @Suppress("LongParameterList")
    fun interface FileFetcher {
        @Throws(Exception::class)
        fun fetch(
            relative: String,
            expectedSha256: String,
            displayName: String,
            target: File,
            progress: CactusWhistleModelDownloader.Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        )
    }

    constructor(store: TinyVocaPackStore) : this(
        store,
        FileFetcher { relative, expectedSha256, displayName, target, progress, clock, cancel ->
            fetchFromHuggingFace(
                relative,
                expectedSha256,
                displayName,
                target,
                progress,
                clock,
                cancel,
            )
        },
        LongSupplier { System.currentTimeMillis() },
    )

    /** Downloads and verifies all pinned pack files into [stagingDir]. */
    @JvmName("downloadToStaging")
    @Throws(Exception::class)
    internal fun downloadToStaging(
        stagingDir: File,
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val entries = TinyVocaPackManifest.expectedSha256()
        val totalFiles = entries.size
        var index = 0
        for ((relative, expected) in entries) {
            cancel?.throwIfCancelled()
            index++
            val shortName = if (relative.contains("/")) {
                relative.substring(relative.lastIndexOf('/') + 1)
            } else {
                relative
            }
            val displayName = "($index/$totalFiles) $shortName"
            val target = File(stagingDir, relative)
            val parent = target.parentFile
            parent?.mkdirs()
            fetcher.fetch(relative, expected, displayName, target, progress, clock, cancel)
        }
    }

    /** Synchronous download helper kept for direct callers/tests. */
    fun download(progress: Progress?) {
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            progress?.onError("tiny-voca download already in progress")
            return
        }
        try {
            val staging = store.stagingDir()
            store.discardStaging()
            val adapter: CactusWhistleModelDownloader.Progress? = if (progress == null) {
                null
            } else {
                object : CactusWhistleModelDownloader.Progress {
                    override fun onFile(name: String, written: Long, total: Long) {
                        progress.onFile(name, written, total)
                    }

                    override fun onDone(modelFile: File) {
                        // Parity: pack completion uses Progress.onDone() below.
                    }

                    override fun onError(message: String) {
                        // Parity: pack errors use Progress.onError() below.
                    }
                }
            }
            downloadToStaging(staging, adapter, null)
            TinyVocaPackDownloadTask.promoteStagingToRoot(staging, store.root())
            store.markComplete()
            store.discardStaging()
            progress?.onDone()
        } catch (failed: Exception) {
            store.discardStaging()
            progress?.onError(failed.message ?: failed.toString())
        } finally {
            IN_FLIGHT.set(false)
        }
    }

    companion object {
        private val IN_FLIGHT = AtomicBoolean()

        @Volatile
        private var boundUi: UiCallbacks? = null

        @Volatile
        private var pendingBackgroundError: String? = null

        @JvmStatic
        fun isDownloading(): Boolean =
            IN_FLIGHT.get() ||
                ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.TINY_VOCA)

        @JvmStatic
        fun bindUi(callbacks: UiCallbacks?) {
            boundUi = callbacks
        }

        @JvmStatic
        fun unbindUi(callbacks: UiCallbacks?) {
            if (boundUi === callbacks) boundUi = null
        }

        @JvmStatic
        @JvmName("clearBoundUiForTests")
        internal fun clearBoundUiForTests() {
            boundUi = null
        }

        @JvmStatic
        @JvmName("resetInFlightForTests")
        internal fun resetInFlightForTests() {
            IN_FLIGHT.set(false)
        }

        @JvmStatic
        @JvmName("resetPendingBackgroundErrorForTests")
        internal fun resetPendingBackgroundErrorForTests() {
            pendingBackgroundError = null
        }

        @JvmStatic
        @JvmName("notifyUiProgress")
        internal fun notifyUiProgress(name: String, written: Long, total: Long) {
            boundUi?.onProgress(name, written, total)
        }

        @JvmStatic
        @JvmName("notifyUiDone")
        internal fun notifyUiDone() {
            val ui = boundUi
            if (ui != null) {
                ui.onDone()
            } else {
                pendingBackgroundError = null
            }
        }

        @JvmStatic
        @JvmName("notifyUiError")
        internal fun notifyUiError(message: String) {
            val ui = boundUi
            if (ui != null) {
                ui.onError(message)
            } else {
                pendingBackgroundError = message
            }
        }

        @JvmStatic
        @JvmName("notifyUiCancelled")
        internal fun notifyUiCancelled() {
            boundUi?.onCancelled()
            pendingBackgroundError = null
        }

        @JvmStatic
        fun consumePendingBackgroundError(): String? {
            val message = pendingBackgroundError
            pendingBackgroundError = null
            return message
        }

        @Throws(Exception::class)
        @Suppress("LongParameterList", "UseCheckOrError")
        private fun fetchFromHuggingFace(
            relative: String,
            expectedSha256: String,
            displayName: String,
            target: File,
            progress: CactusWhistleModelDownloader.Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        ) {
            val url = URL(TinyVocaPackManifest.HF_BASE + relative)
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            try {
                cancel?.bindHttpConnection(connection)
                connection.connect()
                val code = connection.responseCode
                if (code < 200 || code >= 300) {
                    throw IllegalStateException("$relative: HTTP $code")
                }
                val total = connection.contentLengthLong
                val parent = target.parentFile
                parent?.mkdirs()
                connection.inputStream.use { input ->
                    CactusWhistleModelDownloader.writeAndVerifySha256(
                        input,
                        expectedSha256,
                        displayName,
                        target,
                        total,
                        progress,
                        clock,
                        cancel,
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}
