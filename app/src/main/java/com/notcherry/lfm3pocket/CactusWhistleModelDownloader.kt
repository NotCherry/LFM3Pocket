package com.notcherry.lfm3pocket

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.LongSupplier

/** Downloads the pinned Cactus Whistle model from Hugging Face on explicit user action. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
class CactusWhistleModelDownloader(
    private val store: CactusWhistleModelStore,
    private val fetcher: ModelFetcher,
    private val clock: LongSupplier,
) {
    interface Progress {
        fun onFile(name: String, written: Long, total: Long)
        fun onDone(modelFile: File)
        fun onError(message: String)
    }

    /** UI callbacks for an active Activity; not held across recreation beyond the current instance. */
    interface UiCallbacks {
        fun onProgress(name: String, written: Long, total: Long)
        fun onDone(modelFile: File)
        fun onError(message: String)
        fun onCancelled()
    }

    @Suppress("LongParameterList")
    fun interface ModelFetcher {
        @Throws(Exception::class)
        fun fetch(
            name: String,
            expectedSha256: String,
            target: File,
            progress: Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        )
    }

    constructor(store: CactusWhistleModelStore) : this(
        store,
        ModelFetcher { name, expectedSha256, target, progress, clock, cancel ->
            fetchFromHuggingFace(name, expectedSha256, target, progress, clock, cancel)
        },
        LongSupplier { System.currentTimeMillis() },
    )

    /**
     * Writes the pinned model to [partial] with SHA-256 verification (no atomic install).
     * Used by [ModelDownloadCoordinator]; does not manage single-flight.
     */
    @JvmName("fetchToPartial")
    @Throws(Exception::class)
    internal fun fetchToPartial(
        partial: File,
        progress: Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        fetcher.fetch(
            CactusWhistleModelManifest.FILE_NAME,
            CactusWhistleModelManifest.SHA256,
            partial,
            wrapProgress(progress),
            clock,
            cancel,
        )
    }

    /** Synchronous download for JVM tests; returns false if already in flight. */
    @JvmName("download")
    internal fun download(progress: Progress?): Boolean {
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            return false
        }
        try {
            downloadBody(progress)
            return true
        } finally {
            IN_FLIGHT.set(false)
        }
    }

    private fun downloadBody(progress: Progress?) {
        val target = store.modelFile()
        val temp = store.partialFile()
        try {
            store.directory().mkdirs()
            fetcher.fetch(
                CactusWhistleModelManifest.FILE_NAME,
                CactusWhistleModelManifest.SHA256,
                temp,
                wrapProgress(progress),
                clock,
                null,
            )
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
        } catch (failed: Exception) {
            store.discardPartial()
            val message = failed.message ?: failed.toString()
            progress?.onError(message)
            notifyUiError(message)
        }
    }

    private fun wrapProgress(progress: Progress?): Progress =
        object : Progress {
            override fun onFile(name: String, written: Long, total: Long) {
                progress?.onFile(name, written, total)
                notifyUiProgress(name, written, total)
            }

            override fun onDone(modelFile: File) {
                // Parity: completion is signalled by the task, not the fetcher.
            }

            override fun onError(message: String) {
                // Parity: errors are signalled by the task, not the fetcher.
            }
        }

    companion object {
        internal const val PROGRESS_INTERVAL_MS: Long = 250L

        private val IN_FLIGHT = AtomicBoolean()
        private val BOUND_UIS = CopyOnWriteArraySet<UiCallbacks>()

        @Volatile
        private var pendingBackgroundError: String? = null

        @JvmStatic
        fun isDownloading(): Boolean =
            IN_FLIGHT.get() ||
                ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.CACTUS_WHISTLE)

        @JvmStatic
        @JvmName("resetInFlightForTests")
        internal fun resetInFlightForTests() {
            IN_FLIGHT.set(false)
        }

        @JvmStatic
        @JvmName("clearBoundUiForTests")
        internal fun clearBoundUiForTests() {
            BOUND_UIS.clear()
        }

        @JvmStatic
        fun bindUi(callbacks: UiCallbacks?) {
            if (callbacks != null) BOUND_UIS.add(callbacks)
        }

        @JvmStatic
        fun unbindUi(callbacks: UiCallbacks?) {
            if (callbacks != null) BOUND_UIS.remove(callbacks)
        }

        @JvmStatic
        @JvmName("notifyUiProgress")
        internal fun notifyUiProgress(name: String, written: Long, total: Long) {
            for (ui in BOUND_UIS) {
                ui.onProgress(name, written, total)
            }
        }

        @JvmStatic
        @JvmName("notifyUiDone")
        internal fun notifyUiDone(modelFile: File) {
            if (BOUND_UIS.isNotEmpty()) {
                for (ui in BOUND_UIS) {
                    ui.onDone(modelFile)
                }
            } else {
                pendingBackgroundError = null
            }
        }

        @JvmStatic
        @JvmName("notifyUiError")
        internal fun notifyUiError(message: String) {
            if (BOUND_UIS.isNotEmpty()) {
                for (ui in BOUND_UIS) {
                    ui.onError(message)
                }
            } else {
                pendingBackgroundError = message
            }
        }

        @JvmStatic
        @JvmName("notifyUiCancelled")
        internal fun notifyUiCancelled() {
            for (ui in BOUND_UIS) {
                ui.onCancelled()
            }
            pendingBackgroundError = null
        }

        @JvmStatic
        fun consumePendingBackgroundError(): String? {
            val message = pendingBackgroundError
            pendingBackgroundError = null
            return message
        }

        @JvmStatic
        @JvmName("resetPendingBackgroundErrorForTests")
        internal fun resetPendingBackgroundErrorForTests() {
            pendingBackgroundError = null
        }

        @JvmStatic
        @JvmName("formatProgressLabel")
        internal fun formatProgressLabel(name: String?, written: Long, total: Long): String {
            if (total > 0) {
                val percent = minOf(100L, (written * 100L) / total).toInt()
                return "$name · $percent%"
            }
            return "$name · $written B"
        }

        @Suppress("LongParameterList", "UseCheckOrError")
        @Throws(Exception::class)
        private fun fetchFromHuggingFace(
            name: String,
            expectedSha256: String,
            target: File,
            progress: Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        ) {
            val url = URL(CactusWhistleModelManifest.HF_BASE + name)
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            try {
                cancel?.bindHttpConnection(connection)
                connection.connect()
                val code = connection.responseCode
                if (code < 200 || code >= 300) {
                    throw IllegalStateException("$name: HTTP $code")
                }
                val total = connection.contentLengthLong
                val parent = target.parentFile
                parent?.mkdirs()
                connection.inputStream.use { input ->
                    writeAndVerifySha256(
                        input,
                        expectedSha256,
                        name,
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

        @JvmStatic
        @JvmName("writeAndVerifySha256")
        @Suppress("LongParameterList")
        @Throws(Exception::class)
        internal fun writeAndVerifySha256(
            input: InputStream,
            expectedSha256: String,
            name: String,
            target: File,
            total: Long,
            progress: Progress?,
            clock: LongSupplier,
        ) {
            writeAndVerifySha256(input, expectedSha256, name, target, total, progress, clock, null)
        }

        @JvmStatic
        @JvmName("writeAndVerifySha256")
        @Throws(Exception::class)
        @Suppress(
            "LongParameterList",
            "LoopWithTooManyJumpStatements",
            "NestedBlockDepth",
            "ThrowsCount",
            "UseCheckOrError",
        )
        internal fun writeAndVerifySha256(
            input: InputStream,
            expectedSha256: String,
            name: String,
            target: File,
            total: Long,
            progress: Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        ) {
            val digest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(8192)
                var written = 0L
                var lastProgressMs = Long.MIN_VALUE
                while (true) {
                    cancel?.throwIfCancelled()
                    val read: Int
                    try {
                        read = input.read(buffer)
                    } catch (io: IOException) {
                        if (cancel != null && cancel.isCancelled) {
                            throw ModelDownloadCancelledException()
                        }
                        throw io
                    }
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    written += read
                    if (progress != null) {
                        val now = clock.asLong
                        if (lastProgressMs == Long.MIN_VALUE ||
                            now - lastProgressMs >= PROGRESS_INTERVAL_MS
                        ) {
                            progress.onFile(name, written, total)
                            lastProgressMs = now
                        }
                    }
                }
                progress?.onFile(name, written, total)
            }
            val actual = toHex(digest.digest())
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                target.delete()
                throw IllegalStateException(
                    "$name: SHA-256 mismatch (expected $expectedSha256, got $actual)",
                )
            }
        }

        private fun toHex(hash: ByteArray): String {
            val hex = StringBuilder(hash.size * 2)
            for (value in hash) {
                hex.append(String.format(Locale.US, "%02x", value))
            }
            return hex.toString()
        }
    }
}
