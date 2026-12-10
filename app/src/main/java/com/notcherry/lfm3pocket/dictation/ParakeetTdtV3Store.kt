package com.notcherry.lfm3pocket.dictation

import android.content.Context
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

/**
 * Manages app-private storage, SHA-256 verification, and whole-file download orchestration
 * for the optional Parakeet TDT 0.6B v3 INT8 multilingual ASR pack (ADR 0065).
 *
 * Follows ADR 0022 §6: no HTTP Range resume; already-verified complete files on disk are
 * skipped, and any interrupted `.partial` file is deleted on error or cancellation.
 */
class ParakeetTdtV3Store(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, DIR_NAME))

    companion object {
        const val DIR_NAME = "parakeet-tdt-v3"
        private const val MARKER_FILE = ".parakeet-v3-complete"
        private const val REVISION_FILE = ".parakeet-v3-revision"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val IO_BUFFER_BYTES = 64 * 1024
    }

    private val marker = File(dir, MARKER_FILE)
    private val revisionFile = File(dir, REVISION_FILE)

    fun directory(): File = dir
    fun fileFor(artifact: ParakeetTdtV3Manifest.Artifact): File = File(dir, artifact.fileName)
    fun partialFor(artifact: ParakeetTdtV3Manifest.Artifact): File = File(dir, "${artifact.fileName}.partial")

    fun encoderFile(): File = fileFor(ParakeetTdtV3Manifest.ENCODER)
    fun decoderFile(): File = fileFor(ParakeetTdtV3Manifest.DECODER)
    fun joinerFile(): File = fileFor(ParakeetTdtV3Manifest.JOINER)
    fun tokensFile(): File = fileFor(ParakeetTdtV3Manifest.TOKENS)

    /**
     * Remaining bytes to download (subtracts already-present files matching expected size),
     * bounded below by 1 MB so ModelDownloadPolicies always checks free space.
     */
    fun remainingDownloadBytes(): Long {
        var remaining = 0L
        for (art in ParakeetTdtV3Manifest.ALL_ARTIFACTS) {
            val f = fileFor(art)
            if (!f.isFile || f.length() != art.expectedBytes) {
                remaining += art.expectedBytes
            }
        }
        return remaining.coerceAtLeast(1024L * 1024L)
    }

    fun storedRevision(): String {
        if (!revisionFile.isFile) return ""
        return try {
            revisionFile.readText(StandardCharsets.UTF_8).trim()
        } catch (_: Throwable) {
            ""
        }
    }

    fun isReady(): Boolean {
        if (!marker.isFile) return false
        if (storedRevision() != ParakeetTdtV3Manifest.REVISION_PIN) return false
        return ParakeetTdtV3Manifest.ALL_ARTIFACTS.all { art ->
            val f = fileFor(art)
            f.isFile && f.length() == art.expectedBytes
        }
    }

    fun markComplete() {
        dir.mkdirs()
        revisionFile.writeText(ParakeetTdtV3Manifest.REVISION_PIN, StandardCharsets.UTF_8)
        if (!marker.exists() && !marker.createNewFile()) {
            throw IOException("Could not create Parakeet TDT v3 completion marker")
        }
    }

    fun discardPartials() {
        ParakeetTdtV3Manifest.ALL_ARTIFACTS.forEach { art ->
            try {
                partialFor(art).delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun clear() {
        try {
            marker.delete()
        } catch (_: Throwable) {
        }
        try {
            revisionFile.delete()
        } catch (_: Throwable) {
        }
        ParakeetTdtV3Manifest.ALL_ARTIFACTS.forEach { art ->
            try {
                fileFor(art).delete()
            } catch (_: Throwable) {
            }
            try {
                partialFor(art).delete()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Downloads all 4 pinned Parakeet TDT v3 files into app-private storage, verifying
     * exact byte size and SHA-256 checksum for every file before committing the pack.
     */
    fun downloadAll(
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        downloadArtifacts(
            artifacts = ParakeetTdtV3Manifest.ALL_ARTIFACTS,
            cancelled = cancelled,
            checkCancelled = checkCancelled,
            openStream = { artifact -> openHttpStream(artifact) },
            onProgress = onProgress,
        )
    }

    internal fun downloadArtifacts(
        artifacts: List<ParakeetTdtV3Manifest.Artifact>,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        openStream: (ParakeetTdtV3Manifest.Artifact) -> Pair<InputStream, () -> Unit>,
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        checkCancelled()
        if (cancelled.get()) throw CancellationException("Download cancelled")
        dir.mkdirs()

        val totalBytes = artifacts.sumOf { it.expectedBytes }
        var completedBytes = 0L

        try {
            for (artifact in artifacts) {
                checkCancelled()
                if (cancelled.get()) throw CancellationException("Download cancelled")
                val target = fileFor(artifact)
                if (target.isFile && target.length() == artifact.expectedBytes &&
                    sha256Hex(target) == artifact.sha256
                ) {
                    completedBytes += artifact.expectedBytes
                    onProgress(completedBytes, totalBytes, artifact.fileName)
                    continue
                }

                val partial = partialFor(artifact)
                downloadAndVerifyArtifact(
                    artifact = artifact,
                    partial = partial,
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
            markComplete()
        } catch (t: Throwable) {
            discardPartials()
            throw t
        }
    }

    private fun openHttpStream(artifact: ParakeetTdtV3Manifest.Artifact): Pair<InputStream, () -> Unit> {
        val conn = (URL(artifact.downloadUrl()).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IOException("HTTP $code downloading ${artifact.fileName}")
        }
        return conn.inputStream to { conn.disconnect() }
    }

    private fun downloadAndVerifyArtifact(
        artifact: ParakeetTdtV3Manifest.Artifact,
        partial: File,
        target: File,
        baseBytes: Long,
        totalBytes: Long,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit,
        openStream: (ParakeetTdtV3Manifest.Artifact) -> Pair<InputStream, () -> Unit>,
        onProgress: (Long, Long, String) -> Unit,
    ) {
        val (stream, closer) = openStream(artifact)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(IO_BUFFER_BYTES)
            var fileBytes = 0L
            var lastReportedPct = -1

            stream.use { input ->
                FileOutputStream(partial).use { output ->
                    while (true) {
                        checkCancelled()
                        if (cancelled.get()) throw CancellationException("Download cancelled")
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        fileBytes += read
                        val overall = baseBytes + fileBytes
                        val pct = if (totalBytes > 0L) ((overall * 100L) / totalBytes).toInt() else 0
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
                    "Size mismatch for ${artifact.fileName}: got $fileBytes, expected ${artifact.expectedBytes}",
                )
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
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

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(IO_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }
}
