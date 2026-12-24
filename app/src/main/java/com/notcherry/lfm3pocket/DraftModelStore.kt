package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File

/**
 * Private storage and runtime attachment helper for downloaded speculative
 * draft GGUF models under `filesDir/models/drafts/`.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException")
class DraftModelStore internal constructor(
    private val modelsDir: File,
    private val draftsDir: File,
    private val runtimePrefs: RuntimePreferences?,
    private val attachRuntime: ((File) -> Unit)? = null,
) {
    constructor(context: Context) : this(
        modelsDir = File(context.applicationContext.filesDir, MODELS_DIR_NAME),
        draftsDir = File(context.applicationContext.filesDir, DRAFTS_RELATIVE_DIR),
        runtimePrefs = RuntimePreferences(context.applicationContext),
        attachRuntime = { modelFile ->
            attachToExistingRuntime(context.applicationContext, modelFile)
        },
    )

    fun draftsDir(): File = draftsDir

    fun modelFile(preset: DraftModelManifest.Preset): File = File(draftsDir, preset.fileName)

    fun partialFile(preset: DraftModelManifest.Preset): File = File(draftsDir, "${preset.fileName}.part")

    fun discardPartial(preset: DraftModelManifest.Preset) {
        partialFile(preset).delete()
    }

    fun currentConfiguredDraftPath(): String = runtimePrefs?.draftModelPath().orEmpty()

    fun persistDownloadedModelSelection(preset: DraftModelManifest.Preset) {
        runtimePrefs?.setDraftModel(modelFile(preset).absolutePath, preset.displayName)
    }

    fun deletePreviousDraftIfManaged(previousPath: String?, currentTarget: File) {
        if (previousPath.isNullOrBlank() || ModelImportCoordinator.isContentUri(previousPath)) return
        val previous = File(previousPath)
        val parent = previous.parentFile
        if (previous.absolutePath != currentTarget.absolutePath &&
            (parent == modelsDir || parent == draftsDir)
        ) {
            previous.delete()
        }
    }

    fun attachToRunningModelInBackground(modelFile: File) {
        attachRuntime?.invoke(modelFile)
    }

    companion object {
        const val MODELS_DIR_NAME = "models"
        const val DRAFTS_RELATIVE_DIR = "models/drafts"

        fun deleteManagedDraftFile(filesDir: File, path: String?) {
            if (path.isNullOrBlank() || ModelImportCoordinator.isContentUri(path)) return
            val file = File(path)
            val parent = file.parentFile ?: return
            val modelsDir = File(filesDir, MODELS_DIR_NAME)
            val draftsDir = File(filesDir, DRAFTS_RELATIVE_DIR)
            if (parent == modelsDir || parent == draftsDir) {
                file.delete()
            }
        }

        private fun attachToExistingRuntime(appContext: Context, modelFile: File) {
            val runtime = (appContext as? Lfm3PocketApplication)?.existingRuntime() ?: return
            if (runtime.handle() == 0L) return
            runtime.worker().execute {
                try {
                    runtime.attachDraftModelBlocking(modelFile.absolutePath)
                } catch (_: Throwable) {
                    // Best-effort live attach; preferences already persisted for next model load.
                }
            }
        }
    }
}
