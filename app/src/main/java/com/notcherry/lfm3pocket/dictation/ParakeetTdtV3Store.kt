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
            openStream = { artifact ->
                PackDownloader.openVerifiedHttpStream(
                    VerifiedPackArtifact(
                        artifact.fileName, artifact.downloadUrl(),
                        artifact.expectedBytes, artifact.sha256,
                    ),
                )
            },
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
        val pending = artifacts.toMutableList()
        PackDownloader.downloadVerifiedPack(
            spec = VerifiedPackSpec(
                dir = dir,
                artifacts = artifacts.map {
                    VerifiedPackArtifact(it.fileName, it.downloadUrl(), it.expectedBytes, it.sha256)
                },
                // Parakeet asymmetry: discard partials of ALL manifest artifacts.
                discardPartialNames = ParakeetTdtV3Manifest.ALL_ARTIFACTS.map { it.fileName },
                markerFile = marker,
                markerErrorMessage = "Could not create Parakeet TDT v3 completion marker",
                revisionFile = revisionFile,
                revisionPin = ParakeetTdtV3Manifest.REVISION_PIN,
            ),
            cancelled = cancelled,
            checkCancelled = checkCancelled,
            openStream = { verified ->
                val index = pending.indexOfFirst {
                    it.fileName == verified.fileName && it.downloadUrl() == verified.downloadUrl &&
                        it.expectedBytes == verified.expectedBytes && it.sha256 == verified.sha256
                }
                openStream(pending.removeAt(index))
            },
            onProgress = onProgress,
        )
    }
}
