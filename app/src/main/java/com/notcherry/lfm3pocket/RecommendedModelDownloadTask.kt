package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File

/**
 * Managed download task for the one-tap recommended model package, on
 * the existing [ModelDownloadManager] scheduling (user-initiated job on
 * API 34+, foreground WorkManager below) and [ModelDownloadCoordinator]
 * single-flight/cancel machinery, like the speech packs. Transfer is
 * [ResumablePackDownload] (SHA-256, Range resume, partial kept across
 * cancel/failure — hence [discardPartialOnly] keeps it). On success the
 * pair is registered in [ModelLibraryStore] as the startup default and
 * the model id goes to the bound UI listener for auto-load.
 */
@Suppress("TooManyFunctions") // ModelDownloadTask interface surface plus registration.
class RecommendedModelDownloadTask(context: Context) : ModelDownloadTask {
    private val appContext: Context = context.applicationContext
    private var registeredModelId: String? = null
    private var pendingFailure: RecommendedModelDownload.Failure? = null

    override fun kind(): ModelDownloadKind = ModelDownloadKind.RECOMMENDED_MODEL

    /** Remaining bytes: drives the free-space check and network estimate. */
    override fun expectedBytes(): Long = ResumablePackDownload.remainingBytes(
        modelsDir(),
        RecommendedModelPack.artifacts(variant()),
    )

    override fun progressFileName(): String = variant().displayName

    override fun partialFile(): File =
        File(modelsDir(), variant().modelFile.fileName + ".partial")

    override fun discardPartialOnly() {
        // Keep the partial: cancel and failure both resume from it.
        // Deleting is the explicit UI action in RecommendedModelDownload.
    }

    @Suppress("TooGenericExceptionCaught") // Classify, then rethrow for the coordinator.
    @Throws(Exception::class)
    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        try {
            ResumablePackDownload.download(
                dir = modelsDir(),
                artifacts = RecommendedModelPack.artifacts(variant()),
                cancel = cancel,
            ) { written, total, name ->
                progress?.onFile(name, written, total)
            }
        } catch (cancelled: ModelDownloadCancelledException) {
            throw cancelled
        } catch (failed: Exception) {
            pendingFailure = RecommendedModelDownload.classify(failed)
            throw failed
        }
        cancel?.throwIfCancelled()
        registeredModelId = registerDownloadedModel(
            store = libraryStore(),
            variant = variant(),
            modelFile = RecommendedModelPack.modelFile(appContext.filesDir, variant()),
            projectorFile = RecommendedModelPack.projectorFile(appContext.filesDir, variant()),
            nowMs = System.currentTimeMillis(),
        )
        val modelFile = RecommendedModelPack.modelFile(appContext.filesDir, variant())
        progress?.onDone(modelFile)
        notifyUiDone(modelFile)
    }

    override fun notifyUiDone(modelFile: File) {
        registeredModelId?.let { RecommendedModelDownload.notifyDone(it) }
    }

    override fun notifyUiError(message: String) {
        val failure = pendingFailure
            ?: RecommendedModelDownload.Failure(
                RecommendedModelDownload.ErrorKind.UNKNOWN,
                detail = message,
            )
        RecommendedModelDownload.notifyError(failure, partialBytes())
    }

    override fun notifyUiCancelled() {
        RecommendedModelDownload.notifyCancelled(partialBytes())
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) {
        RecommendedModelDownload.notifyProgress(written, total)
    }

    private fun variant(): RecommendedModelVariant =
        RecommendedModelPack.selectedVariant(appContext)

    private fun modelsDir(): File = RecommendedModelPack.modelsDir(appContext.filesDir)

    private fun partialBytes(): Long = ResumablePackDownload.partialBytes(
        modelsDir(),
        RecommendedModelPack.artifacts(variant()),
    )

    private fun libraryStore(): ModelLibraryStore = ModelLibraryStore(
        appContext.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE),
    )

    companion object {
        /** Registers the pair, pairs explicitly, sets startup default. Returns model id. */
        internal fun registerDownloadedModel(
            store: ModelLibraryStore,
            variant: RecommendedModelVariant,
            modelFile: File,
            projectorFile: File?,
            nowMs: Long,
        ): String {
            val model = store.upsertModel(
                ModelLibraryStore.Source.IMPORTED,
                modelFile.absolutePath,
                variant.displayName,
                modelFile.length(),
                safeInspectSummary(modelFile),
                nowMs,
            )
            if (projectorFile != null) {
                val projector = store.upsertProjector(
                    ModelLibraryStore.Source.IMPORTED,
                    projectorFile.absolutePath,
                    variant.projectorFile?.fileName ?: projectorFile.name,
                    projectorFile.length(),
                    safeInspectSummary(projectorFile),
                    nowMs,
                )
                store.setModelProjector(
                    model.id,
                    ModelLibraryStore.ProjectorPreference.EXPLICIT,
                    projector.id,
                )
            }
            store.setDefaultModel(model.id)
            return model.id
        }

        @Suppress("TooGenericExceptionCaught", "SwallowedException")
        private fun safeInspectSummary(file: File): GgufSelection.MetadataSummary? = try {
            GgufSelection.inspectSummary(file)
        } catch (failed: Throwable) {
            null
        }
    }
}
