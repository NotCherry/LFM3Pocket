package com.notcherry.lfm3pocket

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.function.LongSupplier
import kotlin.math.roundToLong

/** User-facing category for a failed recommended model download (never raw stack traces). */
enum class DownloadErrorKind {
    NO_NETWORK,
    INSUFFICIENT_SPACE,
    SHA_MISMATCH,
    HTTP_ERROR,
    INTERRUPTED,
    UNKNOWN,
    ;

    companion object {
        fun fromThrowable(error: Throwable): DownloadErrorKind {
            val msg = error.message.orEmpty()
            return when {
                error is PackShaMismatchException -> SHA_MISMATCH
                error is UnknownHostException || error is SocketException -> NO_NETWORK
                error is SocketTimeoutException -> INTERRUPTED
                msg.contains("ENOSPC", ignoreCase = true) ||
                    msg.contains("No space left", ignoreCase = true) -> INSUFFICIENT_SPACE
                msg.contains(": HTTP ") -> HTTP_ERROR
                error is IOException -> INTERRUPTED
                else -> UNKNOWN
            }
        }
    }
}

/** Reactive download state observed by the empty chat card and Settings card. */
sealed interface RecommendedDownloadState {
    data object Idle : RecommendedDownloadState

    data class Queued(val variantId: String, val displayName: String) : RecommendedDownloadState

    data class Downloading(
        val variantId: String,
        val displayName: String,
        val fileIndex: Int,
        val fileCount: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val etaSeconds: Long?,
    ) : RecommendedDownloadState

    data class Completed(
        val variantId: String,
        val modelId: String,
        val displayName: String,
    ) : RecommendedDownloadState

    data class Failed(
        val variantId: String,
        val displayName: String,
        val kind: DownloadErrorKind,
        val hasPartialFiles: Boolean,
    ) : RecommendedDownloadState
}

/**
 * Exponential moving average (EMA) transfer-rate estimator that excludes bytes
 * already present on disk when resuming so ETA does not spike optimistically.
 */
class DownloadEtaEstimator(private val alpha: Double = 0.25) {
    private var lastBytes: Long = -1L
    private var lastTimeMs: Long = -1L
    private var bytesPerSecond: Double = 0.0

    fun reset() {
        lastBytes = -1L
        lastTimeMs = -1L
        bytesPerSecond = 0.0
    }

    /** Records a progress sample and returns estimated remaining seconds, or null if unknown. */
    @Suppress("ReturnCount")
    fun update(downloadedBytes: Long, totalBytes: Long, nowMs: Long): Long? {
        if (totalBytes <= 0L || downloadedBytes < 0L) return null
        if (downloadedBytes >= totalBytes) return 0L
        if (lastTimeMs < 0L || downloadedBytes < lastBytes) {
            lastBytes = downloadedBytes
            lastTimeMs = nowMs
            bytesPerSecond = 0.0
            return null
        }
        val dtMs = nowMs - lastTimeMs
        val dBytes = downloadedBytes - lastBytes
        if (dtMs >= MIN_SAMPLE_WINDOW_MS && dBytes > 0L) {
            val instantRate = dBytes.toDouble() * 1_000.0 / dtMs.toDouble()
            bytesPerSecond = if (bytesPerSecond <= 0.0) {
                instantRate
            } else {
                alpha * instantRate + (1.0 - alpha) * bytesPerSecond
            }
            lastBytes = downloadedBytes
            lastTimeMs = nowMs
        }
        if (bytesPerSecond <= 1.0) return null
        val remaining = totalBytes - downloadedBytes
        return (remaining.toDouble() / bytesPerSecond).roundToLong().coerceAtLeast(1L)
    }

    companion object {
        private const val MIN_SAMPLE_WINDOW_MS = 200L
    }
}

/**
 * Managed resumable download task for the recommended Liquid AI LFM3 / LFM3-Omni pack.
 *
 * Runs under [ModelDownloadManager] (UIDT on API 34+, WorkManager foreground `dataSync`
 * on API 26–33), downloads `gguf` (+ paired `mmproj` for Omni) with HTTP Range resume
 * and SHA-256 verification, atomically publishes into `filesDir/models/`, and registers
 * the pair as the default model in [ModelLibraryStore].
 */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
class RecommendedModelDownloadTask internal constructor(
    private val modelsDir: File,
    private val variantProvider: () -> RecommendedModelVariant,
    private val fetch: (
        PackDownloadSpec,
        CactusWhistleModelDownloader.Progress?,
        LongSupplier,
        ModelDownloadCancelToken?,
    ) -> Unit,
    private val onPublished: (RecommendedModelVariant, File, File?) -> String,
    private val clock: LongSupplier = LongSupplier { System.currentTimeMillis() },
) : ModelDownloadTask {
    private data class StepContext(
        val variant: RecommendedModelVariant,
        val fileIndex: Int,
        val completedPrefixBytes: Long,
        val upstream: CactusWhistleModelDownloader.Progress?,
    )

    constructor(context: Context) : this(
        modelsDir = File(context.applicationContext.filesDir, MODELS_DIR_NAME),
        variantProvider = { resolveConfiguredVariant(context.applicationContext) },
        fetch = ResumablePackDownloader::download,
        onPublished = { variant, modelFile, projectorFile ->
            registerInLibrary(context.applicationContext, variant, modelFile, projectorFile)
        },
    )

    private val eta = DownloadEtaEstimator()
    private var activeVariant: RecommendedModelVariant? = null

    private fun variant(): RecommendedModelVariant =
        activeVariant ?: variantProvider().also { activeVariant = it }

    override fun kind(): ModelDownloadKind = ModelDownloadKind.RECOMMENDED_LFM3

    override fun expectedBytes(): Long = remainingBytes(modelsDir, variant())

    override fun progressFileName(): String = variant().displayName

    override fun partialFile(): File = partialFor(modelsDir, variant().modelFile)

    override val preservePartialOnFailure: Boolean
        get() = true

    override fun discardPartialOnly() {
        discardPartials(modelsDir, variant())
    }

    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val chosen = variant()
        eta.reset()
        mutableState.value = RecommendedDownloadState.Queued(chosen.id, chosen.displayName)
        if (!modelsDir.isDirectory && !modelsDir.mkdirs()) {
            throw IOException("Cannot create models directory")
        }
        var completedPrefixBytes = 0L
        val published = mutableMapOf<String, File>()
        try {
            chosen.files.forEachIndexed { index, file ->
                val step = StepContext(chosen, index + 1, completedPrefixBytes, progress)
                published[file.fileName] = downloadAndPublishFile(file, step, cancel)
                completedPrefixBytes += file.sizeBytes
            }
            val modelFile = checkNotNull(published[chosen.modelFile.fileName])
            val projectorFile = chosen.projectorFile?.let { published[it.fileName] }
            val modelId = onPublished(chosen, modelFile, projectorFile)
            mutableState.value = RecommendedDownloadState.Completed(chosen.id, modelId, chosen.displayName)
            progress?.onDone(modelFile)
        } catch (cancelled: ModelDownloadCancelledException) {
            mutableState.value = RecommendedDownloadState.Idle
            throw cancelled
        } catch (failed: Exception) {
            if (cancel?.isCancelled == true) {
                mutableState.value = RecommendedDownloadState.Idle
                throw ModelDownloadCancelledException()
            }
            mutableState.value = RecommendedDownloadState.Failed(
                chosen.id,
                chosen.displayName,
                DownloadErrorKind.fromThrowable(failed),
                existingPartialBytes(modelsDir, chosen) > 0L,
            )
            throw failed
        }
    }

    private fun downloadAndPublishFile(
        file: ModelPackFile,
        step: StepContext,
        cancel: ModelDownloadCancelToken?,
    ): File {
        cancel?.throwIfCancelled()
        val dest = finalFor(modelsDir, file)
        if (dest.isFile && dest.length() == file.sizeBytes) return dest
        val partial = partialFor(modelsDir, file)
        fetch(
            PackDownloadSpec(
                url = file.url,
                expectedSha256 = file.expectedSha256,
                displayName = step.variant.displayName,
                errorName = file.fileName,
                target = partial,
                totalFallbackBytes = file.sizeBytes,
            ),
            buildStepProgress(step),
            clock,
            cancel,
        )
        cancel?.throwIfCancelled()
        atomicMove(partial, dest)
        return dest
    }

    private fun buildStepProgress(step: StepContext): CactusWhistleModelDownloader.Progress =
        object : CactusWhistleModelDownloader.Progress {
            override fun onFile(name: String, written: Long, total: Long) {
                val totalBytes = step.variant.totalBytes
                val aggregate = (step.completedPrefixBytes + written).coerceAtMost(totalBytes)
                val etaSec = eta.update(aggregate, totalBytes, clock.asLong)
                mutableState.value = RecommendedDownloadState.Downloading(
                    variantId = step.variant.id,
                    displayName = step.variant.displayName,
                    fileIndex = step.fileIndex,
                    fileCount = step.variant.files.size,
                    downloadedBytes = aggregate,
                    totalBytes = totalBytes,
                    etaSeconds = etaSec,
                )
                step.upstream?.onFile(step.variant.displayName, aggregate, totalBytes)
            }

            override fun onDone(modelFile: File) = Unit

            override fun onError(message: String) = Unit
        }

    override fun notifyUiDone(modelFile: File) = Unit

    override fun notifyUiError(message: String) {
        if (mutableState.value is RecommendedDownloadState.Failed) return
        val chosen = variant()
        mutableState.value = RecommendedDownloadState.Failed(
            chosen.id,
            chosen.displayName,
            DownloadErrorKind.UNKNOWN,
            existingPartialBytes(modelsDir, chosen) > 0L,
        )
    }

    override fun notifyUiCancelled() {
        mutableState.value = RecommendedDownloadState.Idle
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) = Unit

    companion object {
        const val MODELS_DIR_NAME: String = "models"
        private val mutableState = MutableStateFlow<RecommendedDownloadState>(RecommendedDownloadState.Idle)
        val state: StateFlow<RecommendedDownloadState> = mutableState.asStateFlow()

        fun isDownloading(): Boolean =
            ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.RECOMMENDED_LFM3)

        fun clearTerminalState() {
            val current = mutableState.value
            if (current is RecommendedDownloadState.Failed ||
                current is RecommendedDownloadState.Completed
            ) {
                mutableState.value = RecommendedDownloadState.Idle
            }
        }

        fun clearQueuedState() {
            if (mutableState.value is RecommendedDownloadState.Queued) {
                mutableState.value = RecommendedDownloadState.Idle
            }
        }

        fun resetForTests() {
            mutableState.value = RecommendedDownloadState.Idle
        }

        fun modelsDir(context: Context): File =
            File(context.applicationContext.filesDir, MODELS_DIR_NAME)

        fun partialFor(dir: File, file: ModelPackFile): File = File(dir, "${file.fileName}.partial")

        fun finalFor(dir: File, file: ModelPackFile): File = File(dir, file.fileName)

        fun existingPartialBytes(dir: File, variant: RecommendedModelVariant): Long =
            variant.files.sumOf { file ->
                val dest = finalFor(dir, file)
                val part = partialFor(dir, file)
                when {
                    dest.isFile && dest.length() == file.sizeBytes -> file.sizeBytes
                    part.isFile -> part.length().coerceAtMost(file.sizeBytes)
                    else -> 0L
                }
            }

        fun remainingBytes(dir: File, variant: RecommendedModelVariant): Long =
            (variant.totalBytes - existingPartialBytes(dir, variant)).coerceAtLeast(0L)

        fun discardPartials(dir: File, variant: RecommendedModelVariant) {
            for (file in variant.files) {
                partialFor(dir, file).delete()
            }
        }

        fun resolveConfiguredVariant(context: Context): RecommendedModelVariant {
            val savedId = RuntimePreferences(context).recommendedModelVariantId()
            return RecommendedModelManifest.byId(savedId) ?: RecommendedModelManifest.OMNI_Q4_K_M
        }

        private fun atomicMove(source: File, target: File) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }

        private fun registerInLibrary(
            context: Context,
            variant: RecommendedModelVariant,
            modelFile: File,
            projectorFile: File?,
        ): String {
            val prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            val store = ModelLibraryStore(prefs)
            val now = System.currentTimeMillis()
            val modelMeta = safeInspectSummary(modelFile)
            val savedModel = store.upsertModel(
                source = ModelLibraryStore.Source.IMPORTED,
                pathOrUri = modelFile.absolutePath,
                displayName = variant.displayName,
                sizeBytes = modelFile.length(),
                meta = modelMeta,
                nowMs = now,
            )
            if (projectorFile != null && projectorFile.isFile) {
                val projMeta = safeInspectSummary(projectorFile)
                val savedProj = store.upsertProjector(
                    source = ModelLibraryStore.Source.IMPORTED,
                    pathOrUri = projectorFile.absolutePath,
                    displayName = projectorFile.name,
                    sizeBytes = projectorFile.length(),
                    meta = projMeta,
                    nowMs = now,
                )
                store.setModelProjector(
                    savedModel.id,
                    ModelLibraryStore.ProjectorPreference.EXPLICIT,
                    savedProj.id,
                )
            }
            store.setDefaultModel(savedModel.id)
            return savedModel.id
        }
    }
}
