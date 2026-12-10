package com.notcherry.lfm3pocket.dictation

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages app-private storage, SHA-256 verification, and cancellable downloads for
 * the optional Parakeet TDT 0.6B v3 INT8 multilingual ASR pack (ADR 0065).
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

    fun hasSufficientFreeSpace(): Boolean {
        dir.mkdirs()
        val usable = dir.usableSpace
        return usable == 0L || usable >= ParakeetTdtV3Manifest.REQUIRED_FREE_BYTES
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
     * Already-verified files on disk are skipped so interrupted downloads resume cleanly.
     */
    fun downloadAll(
        cancelled: AtomicBoolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        if (cancelled.get()) throw CancellationException("Download cancelled")
        dir.mkdirs()
        if (!hasSufficientFreeSpace()) {
            throw IOException("Not enough free storage space (~750 MB required)")
        }

        val totalBytes = ParakeetTdtV3Manifest.TOTAL_BYTES
        var completedBytes = 0L

        try {
            for (artifact in ParakeetTdtV3Manifest.ALL_ARTIFACTS) {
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

    private fun downloadAndVerifyArtifact(
        artifact: ParakeetTdtV3Manifest.Artifact,
        partial: File,
        target: File,
        baseBytes: Long,
        totalBytes: Long,
        cancelled: AtomicBoolean,
        onProgress: (Long, Long, String) -> Unit,
    ) {
        val conn = (URL(artifact.downloadUrl()).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code downloading ${artifact.fileName}")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(IO_BUFFER_BYTES)
            var fileBytes = 0L
            var lastReported = -1L

            conn.inputStream.use { input ->
                FileOutputStream(partial).use { output ->
                    while (true) {
                        if (cancelled.get()) throw CancellationException("Download cancelled")
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        fileBytes += read
                        val overall = baseBytes + fileBytes
                        if (overall - lastReported >= 512 * 1024L || fileBytes == artifact.expectedBytes) {
                            lastReported = overall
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
            conn.disconnect()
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
