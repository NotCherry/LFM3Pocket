package com.notcherry.lfm3pocket

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.function.LongSupplier

/** Reactive download state for curated Liquid AI `lfm3-drafters` presets. */
sealed interface DraftDownloadState {
    data object Idle : DraftDownloadState

    data class Downloading(
        val presetId: String,
        val displayName: String,
        val writtenBytes: Long,
        val totalBytes: Long,
    ) : DraftDownloadState

    data class Completed(
        val presetId: String,
        val file: File,
    ) : DraftDownloadState

    data class Failed(
        val presetId: String,
        val message: String,
    ) : DraftDownloadState
}

/**
 * Managed resumable download task for curated Liquid AI speculative draft GGUFs.
 *
 * Uses [ResumablePackDownloader.download] for HTTP Range resume and SHA-256
 * verification, atomically publishes into `filesDir/models/drafts/`, persists
 * the selection, deletes any replaced managed draft, and attaches live when a
 * target model is already loaded.
 */
@Suppress("TooGenericExceptionCaught")
class DraftModelDownloadTask internal constructor(
    private val store: DraftModelStore,
    private val presetProvider: () -> DraftModelManifest.Preset,
    private val fetch: (
        PackDownloadSpec,
        CactusWhistleModelDownloader.Progress?,
        LongSupplier,
        ModelDownloadCancelToken?,
    ) -> Unit = ResumablePackDownloader::download,
    private val clock: LongSupplier = LongSupplier { System.currentTimeMillis() },
) : ModelDownloadTask {
    constructor(context: Context) : this(
        store = DraftModelStore(context.applicationContext),
        presetProvider = {
            val savedId = RuntimePreferences(context.applicationContext).pendingDraftPresetId()
            DraftModelManifest.fromIdOrDefault(savedId)
        },
    )

    private val chosenPreset: DraftModelManifest.Preset by lazy(LazyThreadSafetyMode.NONE) {
        presetProvider()
    }

    override fun kind(): ModelDownloadKind = ModelDownloadKind.DRAFT_MODEL

    override fun expectedBytes(): Long = chosenPreset.expectedBytes

    override fun progressFileName(): String = chosenPreset.displayName

    override fun partialFile(): File = store.partialFile(chosenPreset)

    override val preservePartialOnFailure: Boolean
        get() = true

    override fun discardPartialOnly() {
        store.discardPartial(chosenPreset)
    }

    override fun execute(
        progress: CactusWhistleModelDownloader.Progress?,
        cancel: ModelDownloadCancelToken?,
    ) {
        val chosen = chosenPreset
        mutableState.value = DraftDownloadState.Downloading(
            presetId = chosen.id,
            displayName = chosen.displayName,
            writtenBytes = 0L,
            totalBytes = chosen.expectedBytes,
        )
        val draftsDir = store.draftsDir()
        if (!draftsDir.isDirectory && !draftsDir.mkdirs()) {
            throw IOException("Cannot create drafts directory")
        }
        val partial = store.partialFile(chosen)
        val target = store.modelFile(chosen)
        val previousDraft = store.currentConfiguredDraftPath()
        try {
            fetch(
                PackDownloadSpec(
                    url = chosen.resolveUrl(),
                    expectedSha256 = chosen.sha256,
                    displayName = chosen.displayName,
                    errorName = chosen.fileName,
                    target = partial,
                    totalFallbackBytes = chosen.expectedBytes,
                ),
                buildDraftProgress(chosen, mutableState, progress),
                clock,
                cancel,
            )
            cancel?.throwIfCancelled()
            moveIntoPlace(partial, target)
            store.persistDownloadedModelSelection(chosen)
            store.deletePreviousDraftIfManaged(previousDraft, target)
            store.attachToRunningModelInBackground(target)
            mutableState.value = DraftDownloadState.Completed(chosen.id, target)
            progress?.onDone(target)
        } catch (cancelled: ModelDownloadCancelledException) {
            mutableState.value = DraftDownloadState.Idle
            throw cancelled
        } catch (failed: Exception) {
            if (cancel?.isCancelled == true) {
                mutableState.value = DraftDownloadState.Idle
                throw ModelDownloadCancelledException()
            }
            mutableState.value = DraftDownloadState.Failed(
                chosen.id,
                failed.message ?: failed.toString(),
            )
            throw failed
        }
    }

    override fun notifyUiDone(modelFile: File) = Unit

    override fun notifyUiError(message: String) {
        if (mutableState.value is DraftDownloadState.Failed) return
        mutableState.value = DraftDownloadState.Failed(chosenPreset.id, message)
    }

    override fun notifyUiCancelled() {
        mutableState.value = DraftDownloadState.Idle
    }

    override fun notifyUiProgress(name: String, written: Long, total: Long) = Unit

    companion object {
        private val mutableState = MutableStateFlow<DraftDownloadState>(DraftDownloadState.Idle)
        val state: StateFlow<DraftDownloadState> = mutableState.asStateFlow()

        fun isDownloading(): Boolean =
            ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.DRAFT_MODEL)

        fun consumeCompletedFile(): File? {
            while (true) {
                val current = mutableState.value as? DraftDownloadState.Completed ?: return null
                if (mutableState.compareAndSet(current, DraftDownloadState.Idle)) {
                    return current.file
                }
            }
        }

        fun consumeError(): String? {
            while (true) {
                val current = mutableState.value as? DraftDownloadState.Failed ?: return null
                if (mutableState.compareAndSet(current, DraftDownloadState.Idle)) {
                    return current.message
                }
            }
        }

        fun resetForTests() {
            mutableState.value = DraftDownloadState.Idle
        }
    }
}

private fun buildDraftProgress(
    chosen: DraftModelManifest.Preset,
    mutableState: MutableStateFlow<DraftDownloadState>,
    upstream: CactusWhistleModelDownloader.Progress?,
): CactusWhistleModelDownloader.Progress =
    object : CactusWhistleModelDownloader.Progress {
        override fun onFile(name: String, written: Long, total: Long) {
            val effectiveTotal = if (total > 0L) total else chosen.expectedBytes
            mutableState.value = DraftDownloadState.Downloading(
                presetId = chosen.id,
                displayName = chosen.displayName,
                writtenBytes = written.coerceAtLeast(0L),
                totalBytes = effectiveTotal,
            )
            upstream?.onFile(chosen.displayName, written, effectiveTotal)
        }

        override fun onDone(modelFile: File) = Unit

        override fun onError(message: String) = Unit
    }

private fun moveIntoPlace(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}
