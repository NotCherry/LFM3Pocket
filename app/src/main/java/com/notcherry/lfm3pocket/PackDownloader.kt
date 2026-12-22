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
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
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

/** One pinned file of a multi-artifact verified pack (dictation stores). */
data class VerifiedPackArtifact(
    val fileName: String,
    val downloadUrl: String,
    val expectedBytes: Long,
    val sha256: String,
)

/**
 * Declarative specification of one verified pack (FP-7.6: a new pack is
 * data, not callbacks). [discardPartialNames] makes the partial-cleanup
 * scope explicit: Parakeet discards partials of every manifest artifact,
 * Speaker/Verified only of the requested subset — preserved as data.
 * [mkdirsBeforeMark] preserves the same asymmetry for completion marking.
 */
data class VerifiedPackSpec(
    val dir: File,
    val artifacts: List<VerifiedPackArtifact>,
    val discardPartialNames: List<String>,
    val markerFile: File,
    val markerErrorMessage: String,
    val revisionFile: File,
    val revisionPin: String,
    val mkdirsBeforeMark: Boolean = true,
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
 *
 * Two commit protocols live here and must not be silently unified:
 * single-file [download] writes direct-to-target (not atomic; SHA
 * mismatch deletes the target), while [downloadVerifiedPack] stages
 * `.partial` files with exact-size + SHA-256 verification and a
 * completion marker written only after every artifact commits.
 * Next addition to this file (resume/Range, one-tap model download,
 * a new protocol) must split the core into its own file first.
 *
 * Also hosts the multi-artifact verified-pack core ([downloadVerifiedPack])
 * shared by the dictation stores (Parakeet, diarization, Nemotron): whole-file
 * skip of already-verified artifacts, `.partial` staging, exact size +
 * SHA-256 verification before rename-commit, partials discarded on error.
 */
@Suppress("TooGenericExceptionCaught", "TooManyFunctions")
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


    private const val VERIFIED_CONNECT_TIMEOUT_MS = 20_000
    private const val VERIFIED_READ_TIMEOUT_MS = 30_000
    private const val VERIFIED_IO_BUFFER_BYTES = 64 * 1024

    /** SHA-256 hex of an on-disk file (verified-pack skip check). */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(VERIFIED_IO_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return toHex(digest.digest())
    }

    /** HTTP stream for one verified-pack artifact (dictation timeout policy). */
    fun openVerifiedHttpStream(
        artifact: VerifiedPackArtifact,
        cancel: ModelDownloadCancelToken? = null,
    ): Pair<InputStream, () -> Unit> {
        val conn = (URL(artifact.downloadUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = VERIFIED_CONNECT_TIMEOUT_MS
            readTimeout = VERIFIED_READ_TIMEOUT_MS
            requestMethod = "GET"
        }
        try {
            cancel?.throwIfCancelled()
            cancel?.bindHttpConnection(conn)
            cancel?.throwIfCancelled()
            val code = conn.responseCode
            check(code in 200..299) { "HTTP $code downloading ${artifact.fileName}" }
            return conn.inputStream to { conn.disconnect() }
        } catch (io: IOException) {
            conn.disconnect()
            throw if (cancel?.isCancelled == true) ModelDownloadCancelledException() else io
        } catch (t: Throwable) {
            conn.disconnect()
            throw t
        }
    }

    /**
     * Multi-artifact verified-pack download (ADR 0022 section 6): no HTTP
     * Range resume; already-verified complete files are skipped; each file is
     * staged as `<name>.partial`, size + SHA-256 verified, then rename-
     * committed. On any error the spec's partials are discarded and the
     * error rethrows; the completion marker/revision are written only
     * after every artifact commits. [openStream] is an internal test seam;
     * production HTTP lives in [openVerifiedHttpStream].
     */
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    fun downloadVerifiedPack(
        spec: VerifiedPackSpec,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        openStream: (VerifiedPackArtifact) -> Pair<InputStream, () -> Unit> =
            { openVerifiedHttpStream(it) },
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        val dir = spec.dir
        val artifacts = spec.artifacts
        checkCancelled()
        if (cancelled.get()) throw CancellationException("Download cancelled")
        dir.mkdirs()

        val totalBytes = artifacts.sumOf { it.expectedBytes }
        var completedBytes = 0L
        try {
            for (artifact in artifacts) {
                checkCancelled()
                if (cancelled.get()) throw CancellationException("Download cancelled")
                val target = File(dir, artifact.fileName)
                if (target.isFile && target.length() == artifact.expectedBytes &&
                    sha256Hex(target) == artifact.sha256
                ) {
                    completedBytes += artifact.expectedBytes
                    onProgress(completedBytes, totalBytes, artifact.fileName)
                    continue
                }
                downloadAndVerifyArtifact(
                    artifact = artifact,
                    partial = File(dir, "${artifact.fileName}.partial"),
                    target = target,
                    baseBytes = completedBytes,
                    totalBytes = totalBytes,
                    cancelled = cancelled,
                    checkCancelled = checkCancelled,
                    openStream = openStream,
                    onProgress = onProgress,
                )
                completedBytes += artifact.expectedBytes
            }
            markVerifiedPackComplete(spec)
        } catch (t: Throwable) {
            discardVerifiedPartials(spec)
            throw t
        }
    }

    private fun discardVerifiedPartials(spec: VerifiedPackSpec) {
        spec.discardPartialNames.forEach { fileName ->
            try {
                File(spec.dir, "$fileName.partial").delete()
            } catch (_: Throwable) {
            }
        }
    }

    private fun markVerifiedPackComplete(spec: VerifiedPackSpec) {
        if (spec.mkdirsBeforeMark) spec.dir.mkdirs()
        spec.revisionFile.writeText(spec.revisionPin, StandardCharsets.UTF_8)
        if (!spec.markerFile.exists() && !spec.markerFile.createNewFile()) {
            throw IOException(spec.markerErrorMessage)
        }
    }

    @Suppress(
        "LongParameterList",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ThrowsCount",
        "LoopWithTooManyJumpStatements",
    )
    private fun downloadAndVerifyArtifact(
        artifact: VerifiedPackArtifact,
        partial: File,
        target: File,
        baseBytes: Long,
        totalBytes: Long,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit,
        openStream: (VerifiedPackArtifact) -> Pair<InputStream, () -> Unit>,
        onProgress: (Long, Long, String) -> Unit,
    ) {
        val (stream, closer) = openStream(artifact)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(VERIFIED_IO_BUFFER_BYTES)
            var fileBytes = 0L
            var lastReportedPct = -1

            stream.use { input ->
                FileOutputStream(partial).use { output ->
                    while (true) {
                        checkCancelled()
                        if (cancelled.get()) {
                            throw CancellationException("Download cancelled")
                        }
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        fileBytes += read
                        val overall = baseBytes + fileBytes
                        val pct = if (totalBytes > 0L) {
                            ((overall * 100L) / totalBytes).toInt()
                        } else {
                            0
                        }
                        if (pct != lastReportedPct || fileBytes == artifact.expectedBytes) {
                            lastReportedPct = pct
                            onProgress(overall, totalBytes, artifact.fileName)
                        }
                    }
                    output.flush()
                }
            }

            if (fileBytes != artifact.expectedBytes) {
                throw IOException(
                    "Size mismatch for ${artifact.fileName}: " +
                        "got $fileBytes, expected ${artifact.expectedBytes}",
                )
            }
            val actualHash = toHex(digest.digest())
            if (!actualHash.equals(artifact.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 mismatch for ${artifact.fileName}")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace ${artifact.fileName}")
            }
            if (!partial.renameTo(target)) {
                throw IOException("Could not commit ${artifact.fileName}")
            }
        } finally {
            try {
                closer()
            } catch (_: Throwable) {
            }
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
