package com.notcherry.lfm3pocket

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.LongSupplier

/** Downloads a pinned spelabs-ai/tstt model from GitHub Releases on explicit user action. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
class TsttModelDownloader(
    private val store: TsttModelStore,
    private val fetcher: ModelFetcher,
    private val clock: LongSupplier,
) {
    interface UiCallbacks {
        fun onProgress(name: String, written: Long, total: Long)
        fun onDone(modelFile: File)
        fun onError(message: String)
        fun onCancelled()
    }

    fun interface ModelFetcher {
        @Throws(Exception::class)
        fun fetch(
            variant: TsttModelManifest.Variant,
            target: File,
            progress: CactusWhistleModelDownloader.Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        )
    }

    constructor(store: TsttModelStore) : this(
        store,
        ModelFetcher { variant, target, progress, clock, cancel ->
            fetchFromGitHubRelease(variant, target, progress, clock, cancel)
        },
        LongSupplier { System.currentTimeMillis() },
    )

    /**
     * Writes the pinned variant to [partial] with SHA-256 verification (no atomic install).
     * Used by [ModelDownloadCoordinator]; does not manage single-flight.
     */
    @JvmName("fetchToPartial")
    @Throws(Exception::class)
    internal fun fetchToPartial(
        variant: TsttModelManifest.Variant?,
        partial: File,
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val v = variant ?: TsttModelManifest.Variant.TINY
        fetcher.fetch(v, partial, wrapProgress(progress), clock, cancel)
    }

    /** Synchronous download for JVM tests; returns false if already in flight. */
    @JvmName("download")
    internal fun download(
        variant: TsttModelManifest.Variant?,
        progress: CactusWhistleModelDownloader.Progress?,
    ): Boolean {
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            return false
        }
        try {
            downloadBody(variant, progress)
            return true
        } finally {
            IN_FLIGHT.set(false)
        }
    }

    private fun downloadBody(
        variant: TsttModelManifest.Variant?,
        progress: CactusWhistleModelDownloader.Progress?,
    ) {
        val v = variant ?: TsttModelManifest.Variant.TINY
        val target = store.modelFile(v)
        val temp = store.partialFile(v)
        try {
            store.directory().mkdirs()
            fetcher.fetch(v, temp, wrapProgress(progress), clock, null)
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            store.markComplete(v)
            store.persistDownloadedModelSelection(v)
            progress?.onDone(target)
            notifyUiDone(target)
        } catch (failed: Exception) {
            store.discardPartial(v)
            val message = failed.message ?: failed.toString()
            progress?.onError(message)
            notifyUiError(message)
        }
    }

    private fun wrapProgress(
        progress: CactusWhistleModelDownloader.Progress?,
    ): CactusWhistleModelDownloader.Progress =
        object : CactusWhistleModelDownloader.Progress {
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
        private val IN_FLIGHT = AtomicBoolean()
        private val BOUND_UIS = CopyOnWriteArraySet<UiCallbacks>()

        @Volatile
        private var pendingBackgroundError: String? = null

        @JvmStatic
        fun isDownloading(): Boolean =
            IN_FLIGHT.get() ||
                ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.TSTT)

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

        @Throws(Exception::class)
        private fun fetchFromGitHubRelease(
            variant: TsttModelManifest.Variant,
            target: File,
            progress: CactusWhistleModelDownloader.Progress?,
            clock: LongSupplier,
            cancel: ModelDownloadCancelToken?,
        ) {
            val url = URL(variant.downloadUrl())
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            try {
                cancel?.bindHttpConnection(connection)
                connection.connect()
                val code = connection.responseCode
                if (code < 200 || code >= 300) {
                    throw IllegalStateException(variant.fileName + ": HTTP " + code)
                }
                var total = connection.contentLengthLong
                if (total <= 0L) total = variant.expectedBytes
                val parent = target.parentFile
                parent?.mkdirs()
                connection.inputStream.use { input ->
                    CactusWhistleModelDownloader.writeAndVerifySha256(
                        input,
                        variant.sha256,
                        variant.fileName,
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
