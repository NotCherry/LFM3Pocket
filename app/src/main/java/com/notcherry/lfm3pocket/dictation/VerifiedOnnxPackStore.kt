package com.notcherry.lfm3pocket.dictation

import android.content.Context
import com.notcherry.lfm3pocket.PackDownloader
import com.notcherry.lfm3pocket.VerifiedPackArtifact
import com.notcherry.lfm3pocket.VerifiedPackSpec
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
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
            openStream = { entry ->
                PackDownloader.openVerifiedHttpStream(
                    VerifiedPackArtifact(
                        entry.fileName, entry.downloadUrl,
                        entry.expectedBytes, entry.sha256,
                    ),
                )
            },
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
        val pending = entries.toMutableList()
        PackDownloader.downloadVerifiedPack(
            spec = VerifiedPackSpec(
                dir = dir,
                artifacts = entries.map {
                    VerifiedPackArtifact(it.fileName, it.downloadUrl, it.expectedBytes, it.sha256)
                },
                discardPartialNames = entries.map { it.fileName },
                markerFile = marker,
                markerErrorMessage = "Could not create completion marker $markerFileName",
                revisionFile = revisionFile,
                revisionPin = revisionPin,
                mkdirsBeforeMark = false,
            ),
            cancelled = cancelled,
            checkCancelled = checkCancelled,
            openStream = { verified ->
                val index = pending.indexOfFirst {
                    it.fileName == verified.fileName && it.downloadUrl == verified.downloadUrl &&
                        it.expectedBytes == verified.expectedBytes && it.sha256 == verified.sha256
                }
                openStream(pending.removeAt(index))
            },
            onProgress = onProgress,
        )
    }
}
