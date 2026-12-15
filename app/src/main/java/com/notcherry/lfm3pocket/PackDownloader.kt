package com.notcherry.lfm3pocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.function.LongSupplier

/** Configuration for one pinned pack file download (ADR 0070 stage 2). */
data class PackDownloadSpec(
    val url: String,
    val expectedSha256: String,
    /** Name shown in progress callbacks. */
    val displayName: String,
    /** Name used in HTTP error messages; defaults to [displayName]. */
    val errorName: String = displayName,
    val target: File,
    /** Used as the progress total when the server reports no content length. */
    val totalFallbackBytes: Long = 0L,
)

/** One throttled progress emission from [PackDownloader.downloadFlow]. */
data class PackDownloadProgress(
    val name: String,
    val written: Long,
    val total: Long,
)

/**
 * Generic pinned-pack downloader shared by the Cactus Whistle, tstt and
 * tiny-voca families: HTTP fetch with redirect/timeout policy, cancel-token
 * binding, throttled progress and SHA-256 verification before publish.
 * Families differ only by [PackDownloadSpec] configuration.
 */
@Suppress("TooGenericExceptionCaught")
object PackDownloader {
    internal const val PROGRESS_INTERVAL_MS: Long = 250L

    /**
     * Blocking download used by the managed download tasks. Progress is
     * reported through the legacy callback; see [downloadFlow] for the
     * coroutines surface.
     */
    @Throws(Exception::class)
    fun download(
        spec: PackDownloadSpec,
        progress: CactusWhistleModelDownloader.Progress?,
        clock: LongSupplier,
        cancel: ModelDownloadCancelToken?,
    ) {
        val connection = URL(spec.url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        try {
            cancel?.throwIfCancelled()
            cancel?.bindHttpConnection(connection)
            cancel?.throwIfCancelled()
            connection.connect()
            val code = connection.responseCode
            if (code < 200 || code >= 300) {
                throw IllegalStateException(spec.errorName + ": HTTP " + code)
            }
            var total = connection.contentLengthLong
            if (total <= 0L && spec.totalFallbackBytes > 0L) {
                total = spec.totalFallbackBytes
            }
            val parent = spec.target.parentFile
            parent?.mkdirs()
            connection.inputStream.use { input ->
                writeAndVerifySha256(
                    input,
                    spec.expectedSha256,
                    spec.displayName,
                    spec.target,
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

    /**
     * Flow surface over [download]: emits throttled progress on IO and
     * completes after SHA-256 verification; failures propagate as exceptions.
     */
    fun downloadFlow(
        spec: PackDownloadSpec,
        clock: LongSupplier = LongSupplier { System.currentTimeMillis() },
    ): Flow<PackDownloadProgress> = callbackFlow {
        // Collector cancellation is the cancel mechanism; the token is
        // internal so stopping never mutates a caller-owned token.
        val token = ModelDownloadCancelToken()
        val progress = object : CactusWhistleModelDownloader.Progress {
            override fun onFile(name: String, written: Long, total: Long) {
                trySend(PackDownloadProgress(name, written, total))
            }

            override fun onDone(modelFile: File) {
                // Completion is signalled by flow completion.
            }

            override fun onError(message: String) {
                // Failures propagate as exceptions from download().
            }
        }
        val job = launch(Dispatchers.IO) {
            try {
                download(spec, progress, clock, token)
                close()
            } catch (failed: Exception) {
                close(failed)
            }
        }
        awaitClose {
            // Collector cancellation stops the transfer (keeps .partial).
            token.requestSystemStop()
            job.cancel()
        }
    }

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
        progress: CactusWhistleModelDownloader.Progress?,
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
