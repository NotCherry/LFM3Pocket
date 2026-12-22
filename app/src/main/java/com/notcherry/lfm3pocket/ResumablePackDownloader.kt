package com.notcherry.lfm3pocket

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.function.LongSupplier

/** Thrown when a downloaded pack fails SHA-256 verification (partial file already deleted). */
class PackShaMismatchException(message: String) : IllegalStateException(message)

/**
 * Resumable HTTP `Range` downloader split out from [PackDownloader] so the
 * core file stays under the 600-line ceiling (ADR 0070).
 *
 * Reuses [PackDownloadSpec], [PackDownloader.PROGRESS_INTERVAL_MS], and
 * [PackDownloader.sha256Hex]. Supports:
 * - Already-complete partial files (verified locally without hitting the network)
 * - HTTP `206 Partial Content` (validates `Content-Range`, hashes prefix, appends)
 * - HTTP `200 OK` fallback (server ignored `Range` -> truncates and writes from 0)
 * - HTTP `416 Range Not Satisfiable` (discards stale partial and retries once from 0)
 */
@Suppress("TooGenericExceptionCaught")
object ResumablePackDownloader {
    private const val HTTP_PARTIAL_CONTENT = 206
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 120_000
    private const val COPY_BUFFER_BYTES = 64 * 1024

    @Throws(Exception::class)
    fun download(
        spec: PackDownloadSpec,
        progress: CactusWhistleModelDownloader.Progress?,
        clock: LongSupplier,
        cancel: ModelDownloadCancelToken?,
    ) {
        val existing = if (spec.target.isFile) spec.target.length() else 0L
        if (existing > 0L && verifyExistingComplete(spec, existing, progress)) {
            return
        }
        if (existing > 0L && spec.target.isFile) {
            if (attemptDownload(spec, existing, progress, clock, cancel)) return
            spec.target.delete()
        }
        check(attemptDownload(spec, 0L, progress, clock, cancel)) {
            "${spec.errorName}: resume reset failed"
        }
    }

    @Suppress("ReturnCount")
    @Throws(Exception::class)
    private fun attemptDownload(
        spec: PackDownloadSpec,
        resumeOffset: Long,
        progress: CactusWhistleModelDownloader.Progress?,
        clock: LongSupplier,
        cancel: ModelDownloadCancelToken?,
    ): Boolean {
        val connection = openConnection(spec.url, resumeOffset)
        try {
            cancel?.throwIfCancelled()
            cancel?.bindHttpConnection(connection)
            cancel?.throwIfCancelled()
            val code = runCancelAware(cancel) {
                connection.connect()
                connection.responseCode
            }
            if (code == HTTP_RANGE_NOT_SATISFIABLE && resumeOffset > 0L) return false
            check(code in 200..299) { "${spec.errorName}: HTTP $code" }
            val contentRange = connection.getHeaderField("Content-Range")
            val isPartial = code == HTTP_PARTIAL_CONTENT && resumeOffset > 0L
            val rangeAccepted = isPartial &&
                contentRange != null &&
                contentRange.trim().startsWith("bytes $resumeOffset-", ignoreCase = true)
            if (isPartial && !rangeAccepted) return false
            val effectiveOffset = if (rangeAccepted) resumeOffset else 0L
            val total = resolveTotalBytes(connection, spec, effectiveOffset, rangeAccepted)
            spec.target.parentFile?.mkdirs()
            val stream = runCancelAware(cancel) { connection.inputStream }
            stream.use { input ->
                streamAndVerify(input, spec, total, effectiveOffset, progress, clock, cancel)
            }
            return true
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String, resumeOffset: Long): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            if (resumeOffset > 0L) {
                setRequestProperty("Range", "bytes=$resumeOffset-")
            }
        }

    private fun resolveTotalBytes(
        connection: HttpURLConnection,
        spec: PackDownloadSpec,
        effectiveOffset: Long,
        rangeAccepted: Boolean,
    ): Long {
        val detected = if (rangeAccepted) {
            val fromHeader = connection.getHeaderField("Content-Range")
                ?.substringAfter('/', "")
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            val fromBody = connection.contentLengthLong
                .takeIf { it > 0L }
                ?.let { effectiveOffset + it }
            fromHeader ?: fromBody
        } else {
            connection.contentLengthLong.takeIf { it > 0L }
        }
        return detected ?: spec.totalFallbackBytes.coerceAtLeast(0L)
    }

    private fun verifyExistingComplete(
        spec: PackDownloadSpec,
        existing: Long,
        progress: CactusWhistleModelDownloader.Progress?,
    ): Boolean {
        val sameSize = spec.totalFallbackBytes > 0L && existing == spec.totalFallbackBytes
        val matches = sameSize &&
            PackDownloader.sha256Hex(spec.target).equals(spec.expectedSha256, ignoreCase = true)
        if (matches) {
            progress?.onFile(spec.displayName, existing, existing)
        } else if (sameSize) {
            spec.target.delete()
        }
        return matches
    }

    @Throws(Exception::class)
    @Suppress("LongParameterList", "LoopWithTooManyJumpStatements", "NestedBlockDepth")
    private fun streamAndVerify(
        input: InputStream,
        spec: PackDownloadSpec,
        total: Long,
        existingOffset: Long,
        progress: CactusWhistleModelDownloader.Progress?,
        clock: LongSupplier,
        cancel: ModelDownloadCancelToken?,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        val append = existingOffset > 0L
        if (append) {
            hashPrefix(spec.target, digest)
            progress?.onFile(spec.displayName, existingOffset, total)
        }
        var written = existingOffset
        FileOutputStream(spec.target, append).use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var lastProgressMs = Long.MIN_VALUE
            while (true) {
                cancel?.throwIfCancelled()
                val read = readOrThrowCancelled(input, buffer, cancel)
                if (read < 0) break
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                written += read
                lastProgressMs = emitThrottled(progress, spec.displayName, written, total, clock, lastProgressMs)
            }
            progress?.onFile(spec.displayName, written, total)
        }
        if (spec.totalFallbackBytes > 0L && written < spec.totalFallbackBytes) {
            // Truncated body: keep the partial so the next run resumes
            // instead of treating it as corruption and deleting it.
            throw IOException(
                "${spec.errorName}: download interrupted at $written of " +
                    "${spec.totalFallbackBytes} bytes",
            )
        }
        val actual = toHex(digest.digest())
        if (!actual.equals(spec.expectedSha256, ignoreCase = true)) {
            spec.target.delete()
            throw PackShaMismatchException(
                "${spec.displayName}: SHA-256 mismatch (expected ${spec.expectedSha256}, got $actual)",
            )
        }
    }

    private fun readOrThrowCancelled(
        input: InputStream,
        buffer: ByteArray,
        cancel: ModelDownloadCancelToken?,
    ): Int = try {
        input.read(buffer)
    } catch (io: IOException) {
        if (cancel != null && cancel.isCancelled) throw ModelDownloadCancelledException()
        throw io
    }

    @Suppress("LongParameterList")
    private fun emitThrottled(
        progress: CactusWhistleModelDownloader.Progress?,
        name: String,
        written: Long,
        total: Long,
        clock: LongSupplier,
        lastProgressMs: Long,
    ): Long {
        val now = if (progress != null) clock.asLong else lastProgressMs
        val shouldEmit = progress != null &&
            (lastProgressMs == Long.MIN_VALUE || now - lastProgressMs >= PackDownloader.PROGRESS_INTERVAL_MS)
        if (shouldEmit) {
            progress?.onFile(name, written, total)
        }
        return if (shouldEmit) now else lastProgressMs
    }

    private fun hashPrefix(file: File, digest: MessageDigest) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        FileInputStream(file).use { stream ->
            var read = stream.read(buffer)
            while (read >= 0) {
                if (read > 0) digest.update(buffer, 0, read)
                read = stream.read(buffer)
            }
        }
    }

    private fun toHex(hash: ByteArray): String =
        buildString(hash.size * 2) {
            for (value in hash) append(String.format(Locale.US, "%02x", value))
        }
}

private inline fun <T> runCancelAware(cancel: ModelDownloadCancelToken?, block: () -> T): T =
    try {
        block()
    } catch (io: IOException) {
        throw if (cancel?.isCancelled == true) ModelDownloadCancelledException() else io
    }
