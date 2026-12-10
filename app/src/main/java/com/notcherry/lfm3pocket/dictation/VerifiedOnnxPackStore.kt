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
 * Reusable SHA-256-verified app-private storage & whole-file download helper (ADR 0022 §6)
 * for multi-artifact ONNX model packs (Nemotron 3.5 Streaming ASR, Nemotron-3 Diarization).
 */
class VerifiedOnnxPackStore(
    private val dir: File,
    private val markerFileName: String,
    private val revisionFileName: String,
    private val revisionPin: String,
    private val artifacts: List<Entry>,
) {
    data class Entry(
        val fileName: String,
        val downloadUrl: String,
        val expectedBytes: Long,
        val sha256: String,
    )

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val IO_BUFFER_BYTES = 64 * 1024

        fun forNemotronStreamingAsr(context: Context): VerifiedOnnxPackStore =
            forNemotronStreamingAsr(File(context.applicationContext.filesDir, "nemotron-3.5-asr-streaming"))

        fun forNemotronStreamingAsr(dir: File): VerifiedOnnxPackStore = VerifiedOnnxPackStore(
            dir = dir,
            markerFileName = ".nemotron-asr-complete",
            revisionFileName = ".nemotron-asr-revision",
            revisionPin = NemotronStreamingAsrManifest.REVISION_PIN,
            artifacts = NemotronStreamingAsrManifest.ALL_ARTIFACTS.map {
                Entry(it.fileName, it.downloadUrl(), it.expectedBytes, it.sha256)
            },
        )

        fun forNemotronStreamingDiarizer(context: Context): VerifiedOnnxPackStore =
            forNemotronStreamingDiarizer(File(context.applicationContext.filesDir, "nemotron-3-diarization"))

        fun forNemotronStreamingDiarizer(dir: File): VerifiedOnnxPackStore = VerifiedOnnxPackStore(
            dir = dir,
            markerFileName = ".nemotron-diar-complete",
            revisionFileName = ".nemotron-diar-revision",
            revisionPin = NemotronStreamingDiarizerManifest.REVISION_PIN,
            artifacts = NemotronStreamingDiarizerManifest.ALL_ARTIFACTS.map {
                Entry(it.fileName, it.downloadUrl(), it.expectedBytes, it.sha256)
            },
        )
    }

    private val marker = File(dir, markerFileName)
    private val revisionFile = File(dir, revisionFileName)

    fun fileFor(fileName: String): File = File(dir, fileName)
    fun partialFor(fileName: String): File = File(dir, "$fileName.partial")

    fun remainingDownloadBytes(): Long {
        var remaining = 0L
        for (art in artifacts) {
            val f = fileFor(art.fileName)
            if (!f.isFile || f.length() != art.expectedBytes) {
                remaining += art.expectedBytes
            }
        }
        return remaining.coerceAtLeast(1024L * 1024L)
    }

    fun isReady(): Boolean {
        if (!marker.isFile || !revisionFile.isFile) return false
        val stored = try {
            revisionFile.readText(StandardCharsets.UTF_8).trim()
        } catch (_: Throwable) {
            ""
        }
        if (stored != revisionPin) return false
        return artifacts.all { art ->
            val f = fileFor(art.fileName)
            f.isFile && f.length() == art.expectedBytes
        }
    }

    fun discardPartials(entries: List<Entry> = artifacts) {
        entries.forEach { art ->
            try {
                partialFor(art.fileName).delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun clear() {
        try { marker.delete() } catch (_: Throwable) {}
        try { revisionFile.delete() } catch (_: Throwable) {}
        artifacts.forEach { art ->
            try { fileFor(art.fileName).delete() } catch (_: Throwable) {}
            try { partialFor(art.fileName).delete() } catch (_: Throwable) {}
        }
    }

    fun downloadAll(
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        downloadEntries(
            entries = artifacts,
            cancelled = cancelled,
            checkCancelled = checkCancelled,
            openStream = { entry -> openHttpStream(entry) },
            onProgress = onProgress,
        )
    }

    internal fun downloadEntries(
        entries: List<Entry>,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        openStream: (Entry) -> Pair<InputStream, () -> Unit>,
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        checkCancelled()
        if (cancelled.get()) throw CancellationException("Download cancelled")
        dir.mkdirs()

        val totalBytes = entries.sumOf { it.expectedBytes }
        var completedBytes = 0L
        try {
            for (entry in entries) {
                checkCancelled()
                if (cancelled.get()) throw CancellationException("Download cancelled")
                val target = fileFor(entry.fileName)
                if (target.isFile && target.length() == entry.expectedBytes && sha256Hex(target) == entry.sha256) {
                    completedBytes += entry.expectedBytes
                    onProgress(completedBytes, totalBytes, entry.fileName)
                    continue
                }
                downloadAndVerify(entry, partialFor(entry.fileName), target, completedBytes, totalBytes, cancelled, checkCancelled, openStream, onProgress)
                completedBytes += entry.expectedBytes
            }
            revisionFile.writeText(revisionPin, StandardCharsets.UTF_8)
            if (!marker.exists() && !marker.createNewFile()) {
                throw IOException("Could not create completion marker $markerFileName")
            }
        } catch (t: Throwable) {
            discardPartials(entries)
            throw t
        }
    }

    private fun openHttpStream(entry: Entry): Pair<InputStream, () -> Unit> {
        val conn = (URL(entry.downloadUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IOException("HTTP $code downloading ${entry.fileName}")
        }
        return conn.inputStream to { conn.disconnect() }
    }

    private fun downloadAndVerify(
        entry: Entry,
        partial: File,
        target: File,
        baseBytes: Long,
        totalBytes: Long,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit,
        openStream: (Entry) -> Pair<InputStream, () -> Unit>,
        onProgress: (Long, Long, String) -> Unit,
    ) {
        val (stream, closer) = openStream(entry)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(IO_BUFFER_BYTES)
            var fileBytes = 0L
            var lastPct = -1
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
                        if (pct != lastPct || fileBytes == entry.expectedBytes) {
                            lastPct = pct
                            onProgress(overall, totalBytes, entry.fileName)
                        }
                    }
                    output.flush()
                }
            }
            if (fileBytes != entry.expectedBytes) {
                throw IOException("Size mismatch for ${entry.fileName}: got $fileBytes, expected ${entry.expectedBytes}")
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
            if (!actualHash.equals(entry.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 mismatch for ${entry.fileName}")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace ${entry.fileName}")
            }
            if (!partial.renameTo(target)) {
                throw IOException("Could not commit ${entry.fileName}")
            }
        } finally {
            try { closer() } catch (_: Throwable) {}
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
