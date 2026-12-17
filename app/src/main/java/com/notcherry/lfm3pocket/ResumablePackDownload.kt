package com.notcherry.lfm3pocket

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.function.LongSupplier

/** Downloaded bytes do not match the pinned SHA-256; the partial was deleted. */
class PackChecksumException(fileName: String) : IOException("SHA-256 mismatch for $fileName")

/** Server answered with a non-success HTTP status. */
class PackHttpException(val statusCode: Int, fileName: String) :
    IOException("HTTP $statusCode downloading $fileName")

/** Stream ended before the pinned size; the partial is kept for resume. */
class PackInterruptedException(fileName: String) :
    IOException("Download interrupted for $fileName")

/**
 * Range-resume variant of the verified-pack core for large packages
 * (one-tap model download). [PackDownloader.downloadVerifiedPack] has no
 * HTTP Range resume and discards partials on error — fine for small
 * dictation packs, not for a ~1.4 GB model. Here each artifact stages as
 * `<name>.partial`; an interrupted or cancelled transfer keeps the
 * partial and the next run continues with `Range: bytes=<partial>-`
 * (clean restart when the server ignores Range). Exact size + SHA-256
 * are verified before the rename-commit and already-verified artifacts
 * are skipped, as in the verified-pack core. A checksum mismatch deletes
 * the partial: resuming corrupt bytes can never converge.
 */
@Suppress("TooManyFunctions")
object ResumablePackDownload {
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 120_000
    private const val IO_BUFFER_BYTES = 64 * 1024
    private const val PROGRESS_INTERVAL_MS = 250L
    private const val HTTP_PARTIAL = 206
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416

    /** One opened artifact response; [stream] is null on error statuses. */
    class Response(val statusCode: Int, val stream: InputStream?, val closer: () -> Unit)

    /** Test seam for the HTTP layer; production uses [openHttp]. */
    fun interface Opener {
        @Throws(IOException::class)
        fun open(artifact: VerifiedPackArtifact, offsetBytes: Long): Response
    }

    /**
     * Downloads every artifact into [dir], reporting overall
     * (written, total, fileName) progress including resumed bytes.
     * Throws on cancel/error with partials kept for the next resume,
     * except checksum mismatch which deletes the corrupt partial.
     */
    @Suppress("LongParameterList") // Same shape as PackDownloader.downloadVerifiedPack.
    @Throws(IOException::class)
    fun download(
        dir: File,
        artifacts: List<VerifiedPackArtifact>,
        cancel: ModelDownloadCancelToken?,
        clock: LongSupplier = LongSupplier { System.currentTimeMillis() },
        opener: Opener = Opener { artifact, offset -> openHttp(artifact, offset, cancel) },
        onProgress: (written: Long, total: Long, fileName: String) -> Unit,
    ) {
        dir.mkdirs()
        val totalBytes = artifacts.sumOf { it.expectedBytes }
        var completedBytes = 0L
        for (artifact in artifacts) {
            cancel?.throwIfCancelled()
            val session = Session(cancel, clock, opener, completedBytes, totalBytes, onProgress)
            downloadArtifact(dir, artifact, session)
            completedBytes += artifact.expectedBytes
            onProgress(completedBytes, totalBytes, artifact.fileName)
        }
    }


    /** Bytes already on disk as resumable partials (completed files excluded). */
    fun partialBytes(dir: File, artifacts: List<VerifiedPackArtifact>): Long =
        artifacts.sumOf { if (isCompleteSize(dir, it)) 0L else partialSize(dir, it) }

    /** Bytes still to fetch; size-complete files count as done (SHA checked on download). */
    fun remainingBytes(dir: File, artifacts: List<VerifiedPackArtifact>): Long =
        artifacts.sumOf {
            if (isCompleteSize(dir, it)) 0L else it.expectedBytes - partialSize(dir, it)
        }

    /** Explicit user cleanup of resumable partials; completed files stay. */
    fun discardPartials(dir: File, artifacts: List<VerifiedPackArtifact>) {
        artifacts.forEach { File(dir, partialName(it)).delete() }
    }

    private class Session(
        val cancel: ModelDownloadCancelToken?,
        val clock: LongSupplier,
        val opener: Opener,
        val baseBytes: Long,
        val totalBytes: Long,
        val emit: (Long, Long, String) -> Unit,
    )

    private fun partialName(artifact: VerifiedPackArtifact): String = "${artifact.fileName}.partial"

    private fun partialSize(dir: File, artifact: VerifiedPackArtifact): Long =
        minOf(File(dir, partialName(artifact)).length(), artifact.expectedBytes)

    private fun isCompleteSize(dir: File, artifact: VerifiedPackArtifact): Boolean {
        val target = File(dir, artifact.fileName)
        return target.isFile && target.length() == artifact.expectedBytes
    }

    private fun downloadArtifact(
        dir: File,
        artifact: VerifiedPackArtifact,
        session: Session,
    ) {
        val target = File(dir, artifact.fileName)
        val partial = File(dir, partialName(artifact))
        if (isVerified(target, artifact)) return
        if (partial.length() > artifact.expectedBytes) partial.delete()
        if (partial.isFile && partial.length() == artifact.expectedBytes) {
            if (isVerified(partial, artifact)) return commit(partial, target, artifact)
            partial.delete()
        }
        fetchWithResume(artifact, partial, session)
        commit(partial, target, artifact)
    }

    @Suppress("ThrowsCount", "LoopWithTooManyJumpStatements")
    private fun fetchWithResume(
        artifact: VerifiedPackArtifact,
        partial: File,
        session: Session,
    ) {
        var restarted = false
        while (true) {
            val offset = if (partial.isFile) partial.length() else 0L
            val response = session.opener.open(artifact, offset)
            try {
                when {
                    response.statusCode == HTTP_RANGE_NOT_SATISFIABLE && !restarted -> {
                        partial.delete()
                        restarted = true
                    }
                    response.statusCode !in 200..299 ->
                        throw PackHttpException(response.statusCode, artifact.fileName)
                    else -> return copyResponse(artifact, partial, offset, response, session)
                }
            } finally {
                response.closer()
            }
        }
    }

    @Suppress("ThrowsCount")
    private fun copyResponse(
        artifact: VerifiedPackArtifact,
        partial: File,
        requestedOffset: Long,
        response: Response,
        session: Session,
    ) {
        val resume = requestedOffset > 0L && response.statusCode == HTTP_PARTIAL
        val digest = MessageDigest.getInstance("SHA-256")
        var fileBytes = 0L
        if (resume) {
            hashExisting(partial, digest)
            fileBytes = requestedOffset
        }
        val input = response.stream
            ?: throw PackHttpException(response.statusCode, artifact.fileName)
        FileOutputStream(partial, resume).use { output ->
            fileBytes = copyStream(input, output, digest, fileBytes, artifact, session)
            output.flush()
        }
        if (fileBytes != artifact.expectedBytes) {
            throw PackInterruptedException(artifact.fileName)
        }
        if (!toHex(digest.digest()).equals(artifact.sha256, ignoreCase = true)) {
            partial.delete()
            throw PackChecksumException(artifact.fileName)
        }
    }

    @Suppress("LoopWithTooManyJumpStatements", "LongParameterList")
    private fun copyStream(
        input: InputStream,
        output: FileOutputStream,
        digest: MessageDigest,
        startBytes: Long,
        artifact: VerifiedPackArtifact,
        session: Session,
    ): Long {
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var fileBytes = startBytes
        var lastProgressMs = Long.MIN_VALUE
        session.emit(session.baseBytes + fileBytes, session.totalBytes, artifact.fileName)
        while (true) {
            session.cancel?.throwIfCancelled()
            val read = try {
                input.read(buffer)
            } catch (io: IOException) {
                if (session.cancel != null && session.cancel.isCancelled) throw ModelDownloadCancelledException()
                throw io
            }
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            fileBytes += read
            val now = session.clock.asLong
            if (lastProgressMs == Long.MIN_VALUE || now - lastProgressMs >= PROGRESS_INTERVAL_MS) {
                session.emit(session.baseBytes + fileBytes, session.totalBytes, artifact.fileName)
                lastProgressMs = now
            }
        }
        return fileBytes
    }

    private fun hashExisting(partial: File, digest: MessageDigest) {
        val buffer = ByteArray(IO_BUFFER_BYTES)
        partial.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
    }

    private fun isVerified(file: File, artifact: VerifiedPackArtifact): Boolean =
        file.isFile && file.length() == artifact.expectedBytes &&
            PackDownloader.sha256Hex(file).equals(artifact.sha256, ignoreCase = true)

    private fun commit(partial: File, target: File, artifact: VerifiedPackArtifact) {
        if (target.exists() && !target.delete()) {
            throw IOException("Could not replace ${artifact.fileName}")
        }
        if (!partial.renameTo(target)) throw IOException("Could not commit ${artifact.fileName}")
    }

    private fun openHttp(
        artifact: VerifiedPackArtifact,
        offsetBytes: Long,
        cancel: ModelDownloadCancelToken?,
    ): Response {
        val connection = URL(artifact.downloadUrl).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        if (offsetBytes > 0L) connection.setRequestProperty("Range", "bytes=$offsetBytes-")
        cancel?.bindHttpConnection(connection)
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else null
        return Response(code, stream) { connection.disconnect() }
    }

    private fun toHex(hash: ByteArray): String = hash.joinToString("") { "%02x".format(it) }
}
