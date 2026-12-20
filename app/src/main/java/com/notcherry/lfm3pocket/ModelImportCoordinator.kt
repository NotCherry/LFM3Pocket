@file:Suppress(
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "TooManyFunctions",
)

package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.SharedPreferences
import android.net.Uri
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Coordinates GGUF private-storage import, external SAF URI loading, reusable
 * model/projector library operations, Cactus Whistle `.cact` import, and
 * model reload/unload workflows outside [MainActivity] (#322).
 *
 * [Deps.worker] is the inference worker (`hanami-infer`) on purpose:
 * `loadBlocking` must serialize with inference, unlike attachment I/O which
 * belongs on `ioWorker`.
 */
class ModelImportCoordinator(private val deps: Deps) {
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val runtime: ModelRuntime,
        @JvmField val worker: ExecutorService,
        @JvmField val preferences: Supplier<SharedPreferences>,
        @JvmField val isDestroyed: BooleanSupplier,
        @JvmField val isBusy: BooleanSupplier,
        @JvmField val setBusy: Consumer<Boolean>,
        @JvmField val setChatStatus: Consumer<CharSequence>,
        @JvmField val updateControls: Runnable,
        @JvmField val onModelOperationFinished: Runnable,
        @JvmField val onWhistleImported: Runnable,
    )

    private val activeOperations = AtomicInteger()
    private val activeLoads = AtomicInteger()
    private val activeUnloads = AtomicInteger()

    @Volatile
    private var importCancellation: AtomicBoolean? = null

    private val files = ModelImportFiles(
        deps = deps,
        beginLoad = ::beginLoad,
        endLoad = ::endLoad,
        beginOp = ::beginOp,
        endOp = ::endOp,
        setImportCancellation = { importCancellation = it },
    )

    private val voiceFiles = ModelImportVoiceFiles(
        deps = deps,
        beginOp = ::beginOp,
        endOp = ::endOp,
    )

    fun isImporting(): Boolean = importCancellation != null

    fun isLoadingModel(): Boolean = activeLoads.get() > 0

    fun isUnloadingModel(): Boolean = activeUnloads.get() > 0

    fun isBusy(): Boolean = activeOperations.get() > 0 || importCancellation != null

    private fun beginOp() {
        activeOperations.incrementAndGet()
        deps.setBusy.accept(true)
    }

    private fun endOp() {
        if (activeOperations.decrementAndGet() < 0) activeOperations.set(0)
        deps.setBusy.accept(false)
    }

    private fun beginLoad() {
        activeLoads.incrementAndGet()
        beginOp()
    }

    private fun endLoad() {
        if (activeLoads.decrementAndGet() < 0) activeLoads.set(0)
        endOp()
    }

    private fun beginUnload() {
        activeUnloads.incrementAndGet()
        beginOp()
    }

    private fun endUnload() {
        if (activeUnloads.decrementAndGet() < 0) activeUnloads.set(0)
        endOp()
    }

    private fun libraryStore(): ModelLibraryStore = modelLibraryStore(deps)

    private fun externalStore(): ExternalModelStore = externalModelStore(deps)

    fun librarySnapshot(): ModelLibraryStore.Snapshot = libraryStore().snapshot()

    private fun reconciledSnapshot(): ModelLibraryStore.Snapshot =
        libraryStore().reconcile(externalStore())

    class UiState(
        @JvmField val snapshot: ModelLibraryStore.Snapshot,
        @JvmField val activeModelKey: String,
        @JvmField val modelLabel: String,
        @JvmField val projectorLabel: String,
    )

    fun currentUiState(modelReady: Boolean, modelLoading: Boolean): UiState {
        val snap = librarySnapshot()
        val defaultModel = snap.defaultModel()
        val prefs = deps.preferences.get()
        val activeModelKey = if ((modelReady || modelLoading) && deps.runtime.loadedModelKey().isNotEmpty()) {
            deps.runtime.loadedModelKey()
        } else {
            defaultModel?.pathOrUri ?: prefs.getString("model", "").orEmpty()
        }
        val modelLabel: String = when {
            modelReady && deps.runtime.loadedModelName().isNotEmpty() -> deps.runtime.loadedModelName()
            defaultModel != null -> defaultModel.displayName
            activeModelKey.isEmpty() -> ""
            else -> prefs.getString("model_name", File(activeModelKey).name).orEmpty()
        }
        val projectorLabel: String = when {
            modelReady -> deps.runtime.loadedProjectorName().orEmpty()
            defaultModel != null -> snap.resolveEffectiveProjector(defaultModel)?.displayName ?: ""
            else -> {
                val projector = prefs.getString("mmproj", "").orEmpty()
                if (projector.isEmpty()) {
                    ""
                } else {
                    prefs.getString("projector_name", File(projector).name).orEmpty()
                }
            }
        }
        return UiState(snap, activeModelKey, modelLabel, projectorLabel)
    }

    fun loadDefaultOnStartup(): Boolean {
        val lib = librarySnapshot()
        val defaultModel = lib.defaultModel()
        val previous = defaultModel?.pathOrUri
            ?: deps.preferences.get().getString("model", "").orEmpty()
        val defaultProj = defaultModel?.let { lib.resolveEffectiveProjector(it) }
        val defaultMmproj = defaultProj?.pathOrUri
            ?: deps.preferences.get().getString("mmproj", "").orEmpty()
        if (previous.isNotEmpty() && (isContentUri(previous) || File(previous).isFile)) {
            loadSelectedModel(previous, defaultMmproj)
            return true
        }
        // Reconcile any legacy ExternalModelStore entries off the UI thread.
        deps.worker.execute {
            val reconciled = reconciledSnapshot()
            if (reconciled.models.isNotEmpty()) {
                deps.activity.runOnUiThread {
                    if (!deps.isDestroyed.asBoolean) deps.updateControls.run()
                }
            }
        }
        return false
    }

    fun cancelImportIfActive(): Boolean {
        val active = importCancellation ?: return false
        active.set(true)
        deps.setChatStatus.accept(deps.activity.getString(R.string.status_cancelling_import))
        return true
    }

    fun cancelOnDestroy() {
        importCancellation?.set(true)
    }

    fun reloadSelectedModel() {
        if (deps.isBusy.asBoolean) return
        val snap = librarySnapshot()
        val loadedKey = deps.runtime.loadedModelKey()
        var target = if (loadedKey.isEmpty()) {
            snap.defaultModel()
        } else {
            snap.findModelByPathOrUri(loadedKey)
        }
        if (target == null) target = snap.defaultModel()
        if (target != null) {
            loadSavedModel(target.id)
            return
        }
        val prefs = deps.preferences.get()
        val model = prefs.getString("model", "").orEmpty()
        if (model.isNotEmpty()) loadSelectedModel(model, prefs.getString("mmproj", "").orEmpty())
    }

    fun unloadSelectedModel() {
        if (deps.isBusy.asBoolean || deps.runtime.handle() == 0L) return
        beginUnload()
        deps.setChatStatus.accept(deps.activity.getString(R.string.status_unloading_model))
        deps.updateControls.run()
        deps.runtime.unload("user") {
            endUnload()
            if (deps.isDestroyed.asBoolean) return@unload
            deps.setChatStatus.accept(deps.activity.getString(R.string.status_model_unloaded))
            deps.updateControls.run()
        }
    }

    fun loadSavedModel(modelId: String?) {
        if (deps.isBusy.asBoolean || modelId.isNullOrEmpty()) return
        val snap = librarySnapshot()
        val model = snap.findModelById(modelId) ?: return
        val proj = snap.resolveEffectiveProjector(model)
        loadModelPair(
            model.pathOrUri,
            model.displayName,
            proj?.pathOrUri ?: "",
            proj?.displayName ?: "",
            model.id,
        )
    }

    fun setModelProjector(
        modelId: String?,
        pref: ModelLibraryStore.ProjectorPreference,
        projectorId: String?,
    ) {
        if (deps.isBusy.asBoolean || modelId.isNullOrEmpty()) return
        val store = libraryStore()
        val before = store.snapshot()
        val target = before.findModelById(modelId) ?: return

        val after = store.setModelProjector(modelId, pref, projectorId)
        val updated = after.findModelById(modelId)
        val effective = after.resolveEffectiveProjector(updated)
        val isActive = deps.runtime.handle() != 0L &&
            target.pathOrUri == deps.runtime.loadedModelKey()
        if (isActive) {
            loadModelPair(
                target.pathOrUri,
                target.displayName,
                effective?.pathOrUri ?: "",
                effective?.displayName ?: "",
                target.id,
            )
            return
        }
        val msg = if (effective == null) {
            deps.activity.getString(R.string.projector_set_text_only, target.displayName)
        } else {
            deps.activity.getString(
                R.string.projector_paired_status,
                effective.displayName,
                target.displayName,
            )
        }
        deps.setChatStatus.accept(msg)
        deps.updateControls.run()
    }

    fun setStartupDefaultModel(modelId: String?) {
        if (modelId.isNullOrEmpty()) return
        val store = libraryStore()
        val snap = store.setDefaultModel(modelId)
        val def = snap.defaultModel()
        if (def != null) {
            deps.setChatStatus.accept(
                deps.activity.getString(R.string.startup_default_updated, def.displayName),
            )
        }
        deps.updateControls.run()
    }

    fun setStartupDefaultMode(mode: ModelLibraryStore.StartupDefaultMode) {
        val store = libraryStore()
        store.setStartupDefaultMode(mode, deps.runtime.loadedModelKey())
        deps.setChatStatus.accept(
            deps.activity.getString(
                if (mode == ModelLibraryStore.StartupDefaultMode.LAST_LOADED) {
                    R.string.startup_mode_status_last_loaded
                } else {
                    R.string.startup_mode_status_pinned
                },
            ),
        )
        deps.updateControls.run()
    }

    fun removeSavedModel(modelId: String?) {
        if (deps.isBusy.asBoolean || modelId.isNullOrEmpty()) return
        val store = libraryStore()
        val ext = externalStore()
        val snap = store.snapshot()
        val target = snap.findModelById(modelId) ?: return

        val isActive = deps.runtime.handle() != 0L &&
            target.pathOrUri == deps.runtime.loadedModelKey()
        if (isActive) {
            beginUnload()
            deps.setChatStatus.accept(deps.activity.getString(R.string.status_unloading_model))
            deps.updateControls.run()
            deps.runtime.unload("user") {
                finishRemoveModel(store, ext, modelId)
                endUnload()
                if (!deps.isDestroyed.asBoolean) {
                    deps.updateControls.run()
                }
            }
            return
        }
        finishRemoveModel(store, ext, modelId)
        deps.updateControls.run()
    }

    private fun finishRemoveModel(
        store: ModelLibraryStore,
        ext: ExternalModelStore,
        modelId: String,
    ) {
        val removed = store.removeModel(modelId) ?: return
        if (removed.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            ext.forget(removed.pathOrUri)
        } else {
            deleteImportedModel(deps, removed.pathOrUri)
        }
        deps.setChatStatus.accept(
            deps.activity.getString(R.string.removed_from_library, removed.displayName),
        )
    }

    fun removeSavedProjector(projectorId: String?) {
        if (deps.isBusy.asBoolean || projectorId.isNullOrEmpty()) return
        val store = libraryStore()
        val ext = externalStore()
        val activeUsedProjector = deps.runtime.handle() != 0L &&
            !deps.runtime.loadedProjectorKey().isNullOrEmpty()
        val target = store.snapshot().findProjectorById(projectorId) ?: return
        val needReloadTextOnly = activeUsedProjector &&
            target.pathOrUri == deps.runtime.loadedProjectorKey()
        var activeModelId = ""
        if (needReloadTextOnly) {
            val activeModel = store.snapshot().findModelByPathOrUri(deps.runtime.loadedModelKey())
            if (activeModel != null) activeModelId = activeModel.id
        }

        val removed = store.removeProjector(projectorId) ?: return
        if (removed.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            ext.forget(removed.pathOrUri)
        } else {
            deleteImportedModel(deps, removed.pathOrUri)
        }

        if (needReloadTextOnly && activeModelId.isNotEmpty()) {
            loadSavedModel(activeModelId)
            return
        }
        deps.setChatStatus.accept(
            deps.activity.getString(R.string.removed_from_library, removed.displayName),
        )
        deps.updateControls.run()
    }

    fun importPickedGguf(uri: Uri?, isProjector: Boolean) {
        files.importPickedGguf(uri, isProjector, "")
    }

    fun importPickedGguf(uri: Uri?, isProjector: Boolean, targetModelId: String?) {
        files.importPickedGguf(uri, isProjector, targetModelId)
    }

    fun importDraftGguf(uri: Uri?) {
        files.importDraftGguf(uri)
    }

    fun clearDraftModel() {
        files.clearDraftModel()
    }

    fun openExternalDocument(uri: Uri?, projector: Boolean) {
        files.openExternalDocument(uri, projector, "")
    }

    fun openExternalDocument(uri: Uri?, projector: Boolean, targetModelId: String?) {
        files.openExternalDocument(uri, projector, targetModelId)
    }

    fun importWhistleModel(uri: Uri?) {
        voiceFiles.importWhistleModel(uri)
    }

    fun importTsttModel(uri: Uri?) {
        voiceFiles.importTsttModel(uri)
    }

    fun importMirageModel(uri: Uri?) {
        voiceFiles.importMirageModel(uri)
    }

    fun loadSelectedModel(model: String, projector: String?) {
        val snap = librarySnapshot()
        val found = snap.findModelByPathOrUri(model)
        if (found != null && projector.isNullOrEmpty()) {
            val eff = snap.resolveEffectiveProjector(found)
            loadModelPair(
                found.pathOrUri,
                found.displayName,
                eff?.pathOrUri ?: "",
                eff?.displayName ?: "",
                found.id,
            )
            return
        }
        val modelName = found?.displayName
            ?: deps.preferences.get().getString("model_name", File(model).name).orEmpty()
        val projEntry = if (projector.isNullOrEmpty()) {
            null
        } else {
            snap.findProjectorByPathOrUri(projector)
        }
        val projName = projEntry?.displayName
            ?: if (projector.isNullOrEmpty()) {
                ""
            } else {
                deps.preferences.get().getString("projector_name", File(projector).name).orEmpty()
            }
        loadModelPair(model, modelName, projector ?: "", projName, found?.id ?: "")
    }

    private fun loadModelPair(
        modelKey: String?,
        modelName: String,
        projectorKey: String?,
        projectorName: String,
        libraryModelId: String?,
    ) {
        val targetModel = modelKey ?: ""
        val targetProjector = projectorKey ?: ""
        if (targetModel.isEmpty()) return
        if (isContentUri(targetModel) || isContentUri(targetProjector)) {
            beginLoad()
            deps.updateControls.run()
            deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model))
            deps.worker.execute {
                val ext = externalStore()
                val store = libraryStore()
                try {
                    store.reconcile(ext)
                    val modelSource = resolveLoadSource(targetModel, ext, store, false)
                    val projectorSource = if (targetProjector.isEmpty()) {
                        ModelFileSource.localFile("")
                    } else {
                        resolveLoadSource(targetProjector, ext, store, true)
                    }
                    val ok = deps.runtime.loadBlocking(
                        modelSource,
                        projectorSource,
                        targetModel,
                        modelName,
                        targetProjector,
                        projectorName,
                        false,
                        ModelRuntime.LoadResultCallback { _, statusText ->
                            deps.activity.runOnUiThread {
                                if (!deps.isDestroyed.asBoolean) {
                                    deps.setChatStatus.accept(statusText)
                                }
                            }
                        },
                    )
                    if (ok) {
                        if (!libraryModelId.isNullOrEmpty()) {
                            store.markModelLoaded(libraryModelId, System.currentTimeMillis())
                        }
                        releaseStaleExternalLeases(deps, ext)
                        notifyDefaultContextIfPinned(deps, store.snapshot(), modelName)
                    } else {
                        releaseStaleExternalLeases(deps, ext)
                        if (!deps.isDestroyed.asBoolean) {
                            deps.activity.runOnUiThread {
                                deps.setChatStatus.accept(
                                    "Could not load the selected storage model.",
                                )
                            }
                        }
                    }
                } catch (e: Throwable) {
                    releaseStaleExternalLeases(deps, ext)
                    val message = e.message ?: e.toString()
                    deps.activity.runOnUiThread {
                        if (!deps.isDestroyed.asBoolean) {
                            deps.setChatStatus.accept(
                                deps.activity.getString(R.string.status_storage_model_open_failed, message),
                            )
                        }
                    }
                } finally {
                    deps.activity.runOnUiThread {
                        endLoad()
                        if (!deps.isDestroyed.asBoolean) {
                            deps.updateControls.run()
                            deps.onModelOperationFinished.run()
                        }
                    }
                }
            }
            return
        }
        beginLoad()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.loading_model))
        deps.runtime.load(
            targetModel,
            targetProjector,
            targetModel,
            modelName,
            targetProjector,
            projectorName,
            false,
            ModelRuntime.LoadResultCallback { ok, statusText ->
                var finalStatus: CharSequence = statusText
                if (ok && !libraryModelId.isNullOrEmpty()) {
                    val store = libraryStore()
                    store.markModelLoaded(libraryModelId, System.currentTimeMillis())
                    val pinnedMsg = pinnedDefaultStatusOrNull(deps, store.snapshot(), modelName)
                    if (pinnedMsg != null) finalStatus = pinnedMsg
                }
                endLoad()
                if (deps.isDestroyed.asBoolean) return@LoadResultCallback
                deps.setChatStatus.accept(finalStatus)
                deps.updateControls.run()
                deps.onModelOperationFinished.run()
            },
        )
    }

    companion object {
        @JvmStatic
        fun isContentUri(value: String?): Boolean =
            value != null && value.startsWith("content:")

        @JvmStatic
        fun shouldForgetFailedExternalUri(
            succeeded: Boolean,
            alreadyInLibrary: Boolean,
            alreadyInExternalStore: Boolean,
        ): Boolean = !succeeded && !alreadyInLibrary && !alreadyInExternalStore

    }
}
