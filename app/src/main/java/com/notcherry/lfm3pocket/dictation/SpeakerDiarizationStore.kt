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
 * for the optional Multi-Speaker Diarization ONNX pack (pyannote-segmentation-3.0 +
 * 3D-Speaker CAM++, ADR 0066).
 *
 * Follows ADR 0022 §6: whole-file skip semantics on retry; any interrupted `.partial` file
 * is deleted on error or cancellation.
 */
class SpeakerDiarizationStore(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, DIR_NAME))

    companion object {
        const val DIR_NAME = "diarization-v1"
        private const val MARKER_FILE = ".diarization-v1-complete"
        private const val REVISION_FILE = ".diarization-v1-revision"
    }

    private val marker = File(dir, MARKER_FILE)
    private val revisionFile = File(dir, REVISION_FILE)

    fun directory(): File = dir
    fun fileFor(artifact: SpeakerDiarizationManifest.Artifact): File = File(dir, artifact.fileName)
    fun partialFor(artifact: SpeakerDiarizationManifest.Artifact): File = File(dir, "${artifact.fileName}.partial")

    fun segmentationFile(): File = fileFor(SpeakerDiarizationManifest.SEGMENTATION)
    fun embeddingFile(): File = fileFor(SpeakerDiarizationManifest.EMBEDDING)

    fun remainingDownloadBytes(): Long {
        var remaining = 0L
        for (art in SpeakerDiarizationManifest.ALL_ARTIFACTS) {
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
        if (storedRevision() != SpeakerDiarizationManifest.REVISION_PIN) return false
        return SpeakerDiarizationManifest.ALL_ARTIFACTS.all { art ->
            val f = fileFor(art)
            f.isFile && f.length() == art.expectedBytes
        }
    }

    fun markComplete() {
        dir.mkdirs()
        revisionFile.writeText(SpeakerDiarizationManifest.REVISION_PIN, StandardCharsets.UTF_8)
        if (!marker.exists() && !marker.createNewFile()) {
            throw IOException("Could not create diarization completion marker")
        }
    }

    fun discardPartials(artifacts: List<SpeakerDiarizationManifest.Artifact> = SpeakerDiarizationManifest.ALL_ARTIFACTS) {
        artifacts.forEach { art ->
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
        SpeakerDiarizationManifest.ALL_ARTIFACTS.forEach { art ->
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

    fun downloadAll(
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        downloadArtifacts(
            artifacts = SpeakerDiarizationManifest.ALL_ARTIFACTS,
            cancelled = cancelled,
            checkCancelled = checkCancelled,
            openStream = { artifact ->
                PackDownloader.openVerifiedHttpStream(
                    VerifiedPackArtifact(
                        artifact.fileName, artifact.downloadUrl,
                        artifact.expectedBytes, artifact.sha256,
                    ),
                )
            },
            onProgress = onProgress,
        )
    }

    internal fun downloadArtifacts(
        artifacts: List<SpeakerDiarizationManifest.Artifact>,
        cancelled: AtomicBoolean,
        checkCancelled: () -> Unit = {},
        openStream: (SpeakerDiarizationManifest.Artifact) -> Pair<InputStream, () -> Unit>,
        onProgress: (downloadedBytes: Long, totalBytes: Long, fileName: String) -> Unit,
    ) {
        val pending = artifacts.toMutableList()
        PackDownloader.downloadVerifiedPack(
            spec = VerifiedPackSpec(
                dir = dir,
                artifacts = artifacts.map {
                    VerifiedPackArtifact(it.fileName, it.downloadUrl, it.expectedBytes, it.sha256)
                },
                discardPartialNames = artifacts.map { it.fileName },
                markerFile = marker,
                markerErrorMessage = "Could not create diarization completion marker",
                revisionFile = revisionFile,
                revisionPin = SpeakerDiarizationManifest.REVISION_PIN,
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
