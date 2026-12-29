@file:Suppress(
    "LongMethod",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "MagicNumber",
    "ThrowsCount",
)

package com.notcherry.lfm3pocket

import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.HashSet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * File-import half of [ModelImportCoordinator]: GGUF/draft copy into private
 * storage and external SAF document open. Whistle/tstt voice-model import
 * lives in [ModelImportVoiceFiles].
 * Background work runs on [ModelImportCoordinator.Deps.worker] (the inference
 * worker) because imports finish with `loadBlocking`, which must serialize
 * with inference. Every path catches [Throwable] so OOM cannot strand busy.
 */
internal class ModelImportFiles(
    private val deps: ModelImportCoordinator.Deps,
    private val beginLoad: () -> Unit,
    private val endLoad: () -> Unit,
    private val beginOp: () -> Unit,
    private val endOp: () -> Unit,
    private val setImportCancellation: (AtomicBoolean?) -> Unit,
) {
    fun importPickedGguf(uri: Uri?, isProjector: Boolean, targetModelId: String?) {
        if (deps.isBusy.asBoolean) return
        beginLoad()
        deps.updateControls.run()
        deps.setChatStatus.accept(
            if (isProjector) {
                "Importing projector into private storage..."
            } else {
                deps.activity.getString(R.string.importing_model)
            },
        )
        val cancellation = AtomicBoolean()
        setImportCancellation(cancellation)
        deps.updateControls.run()
        deps.worker.execute {
            var imported: File? = null
            try {
                val store = modelLibraryStore(deps)
                val ext = externalModelStore(deps)
                val snap = store.reconcile(ext)
                val targetModel = resolveTargetModel(deps, snap, targetModelId)
                if (isProjector && targetModel == null) {
                    throw IOException("Import a model before its multimodal projector")
                }
                val docUri = uri ?: throw IOException("Missing document URI")
                var expected = -1L
                var importedName = if (isProjector) "Imported Projector" else "Imported GGUF"
                deps.activity.contentResolver.query(
                    docUri,
                    arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) expected = cursor.getLong(0)
                        if (!cursor.isNull(1)) importedName = cursor.getString(1) ?: importedName
                    }
                }
                imported = ModelImporter(File(deps.activity.filesDir, "models")).importFile(
                    { deps.activity.contentResolver.openInputStream(docUri) },
                    expected,
                    cancellation,
                ) { bytes ->
                    deps.activity.runOnUiThread {
                        if (!deps.isDestroyed.asBoolean && !cancellation.get()) {
                            deps.setChatStatus.accept(
                                "Importing GGUF: ${bytes / 1024 / 1024} MiB. Stop to cancel.",
                            )
                        }
                    }
                }
                if (cancellation.get()) throw IOException("Import cancelled")
                val summary = safeInspectSummary(imported)

                if (!isProjector) {
                    val modelPath = imported.absolutePath
                    val modelSource = ModelFileSource.localFile(modelPath)
                    val autoProj = findAutoMatchForSummary(snap, summary)
                    val projKey = autoProj?.pathOrUri ?: ""
                    val projName = autoProj?.displayName ?: ""
                    val projSource = if (projKey.isEmpty()) {
                        ModelFileSource.localFile("")
                    } else {
                        resolveLoadSource(projKey, ext, store, true)
                    }
                    val loaded = deps.runtime.loadBlocking(
                        modelSource,
                        projSource,
                        modelPath,
                        importedName,
                        projKey,
                        projName,
                        false,
                        ModelRuntime.LoadResultCallback { _, statusText ->
                            deps.activity.runOnUiThread {
                                if (!deps.isDestroyed.asBoolean) {
                                    deps.setChatStatus.accept(statusText)
                                }
                            }
                        },
                    )
                    if (loaded) {
                        store.upsertModel(
                            ModelLibraryStore.Source.IMPORTED,
                            modelPath,
                            importedName,
                            imported.length(),
                            summary,
                            System.currentTimeMillis(),
                        )
                        releaseStaleExternalLeases(deps, ext)
                        notifyDefaultContextIfPinned(deps, store.snapshot(), importedName)
                        imported = null
                    }
                } else {
                    val projPath = imported.absolutePath
                    val projSource = ModelFileSource.localFile(projPath)
                    // targetModel is non-null here: checked before the copy.
                    val target = targetModel
                        ?: throw IOException("Import a model before its multimodal projector")
                    val targetSource = resolveLoadSource(target.pathOrUri, ext, store, false)
                    val loadTargetNow = deps.runtime.handle() == 0L ||
                        target.pathOrUri == deps.runtime.loadedModelKey()
                    if (loadTargetNow) {
                        val loaded = deps.runtime.loadBlocking(
                            targetSource,
                            projSource,
                            target.pathOrUri,
                            target.displayName,
                            projPath,
                            importedName,
                            false,
                            ModelRuntime.LoadResultCallback { _, statusText ->
                                deps.activity.runOnUiThread {
                                    if (!deps.isDestroyed.asBoolean) {
                                        deps.setChatStatus.accept(statusText)
                                    }
                                }
                            },
                        )
                        if (loaded) {
                            val savedProj = store.upsertProjector(
                                ModelLibraryStore.Source.IMPORTED,
                                projPath,
                                importedName,
                                imported.length(),
                                summary,
                                System.currentTimeMillis(),
                            )
                            store.setModelProjector(
                                target.id,
                                ModelLibraryStore.ProjectorPreference.EXPLICIT,
                                savedProj.id,
                            )
                            releaseStaleExternalLeases(deps, ext)
                            imported = null
                        }
                    } else {
                        ModelFileSource.validatePair(targetSource, projSource)
                        val savedProj = store.upsertProjector(
                            ModelLibraryStore.Source.IMPORTED,
                            projPath,
                            importedName,
                            imported.length(),
                            summary,
                            System.currentTimeMillis(),
                        )
                        store.setModelProjector(
                            target.id,
                            ModelLibraryStore.ProjectorPreference.EXPLICIT,
                            savedProj.id,
                        )
                        releaseStaleExternalLeases(deps, ext)
                        imported = null
                        val msg = deps.activity.getString(
                            R.string.projector_paired_status,
                            importedName,
                            target.displayName,
                        )
                        deps.activity.runOnUiThread {
                            if (!deps.isDestroyed.asBoolean) deps.setChatStatus.accept(msg)
                        }
                    }
                }
            } catch (e: Throwable) {
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    if (!deps.isDestroyed.asBoolean) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.status_import_failed, message))
                    }
                }
            } finally {
                imported?.delete()
                setImportCancellation(null)
                deps.activity.runOnUiThread {
                    endLoad()
                    if (!deps.isDestroyed.asBoolean) {
                        deps.updateControls.run()
                        deps.onModelOperationFinished.run()
                    }
                }
            }
        }
    }

    fun importDraftGguf(uri: Uri?) {
        if (deps.isBusy.asBoolean || uri == null) return
        beginOp()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_importing))
        val cancellation = AtomicBoolean()
        setImportCancellation(cancellation)
        deps.updateControls.run()
        deps.worker.execute {
            var imported: File? = null
            try {
                val rp = RuntimePreferences(deps.activity)
                val previousDraft = rp.draftModelPath()
                var expected = -1L
                var importedName = "Draft GGUF"
                deps.activity.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) expected = cursor.getLong(0)
                        if (!cursor.isNull(1)) importedName = cursor.getString(1) ?: importedName
                    }
                }
                imported = ModelImporter(File(deps.activity.filesDir, "models")).importFile(
                    { deps.activity.contentResolver.openInputStream(uri) },
                    expected,
                    cancellation,
                ) { bytes ->
                    deps.activity.runOnUiThread {
                        if (!deps.isDestroyed.asBoolean && !cancellation.get()) {
                            deps.setChatStatus.accept(
                                deps.activity.getString(
                                    R.string.draft_model_importing_progress,
                                    bytes / 1024 / 1024,
                                ),
                            )
                        }
                    }
                }
                if (cancellation.get()) throw IOException("Import cancelled")
                val newPath = imported.absolutePath
                var activeLabel = ""
                val modelLoaded = deps.runtime.handle() != 0L
                if (modelLoaded) {
                    // Validate compatibility against the loaded target BEFORE persisting
                    // preferences or deleting the previous working draft so an
                    // incompatible file never clobbers it.
                    activeLabel = deps.runtime.attachDraftModelBlocking(newPath) ?: ""
                    if (activeLabel.isEmpty()) {
                        // Restore previous draft if one was configured;
                        // `imported` is deleted in finally.
                        if (!previousDraft.isNullOrEmpty() && File(previousDraft).isFile) {
                            deps.runtime.attachDraftModelBlocking(previousDraft)
                        }
                        deps.activity.runOnUiThread {
                            if (!deps.isDestroyed.asBoolean) {
                                deps.setChatStatus.accept(
                                    deps.activity.getString(R.string.draft_model_incompatible),
                                )
                            }
                        }
                        return@execute
                    }
                }
                rp.setDraftModel(newPath, importedName)
                DraftModelStore.deleteManagedDraftFile(deps.activity.filesDir, previousDraft)
                imported = null
                val finalName = importedName
                val finalLabel = activeLabel
                val wasLoaded = modelLoaded
                deps.activity.runOnUiThread {
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    if (!wasLoaded) {
                        deps.setChatStatus.accept(
                            deps.activity.getString(
                                R.string.draft_model_saved_pending,
                                finalName,
                            ),
                        )
                    } else {
                        deps.setChatStatus.accept(
                            deps.activity.getString(
                                R.string.draft_model_loaded,
                                finalName,
                                finalLabel,
                            ),
                        )
                    }
                }
            } catch (e: Throwable) {
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    if (!deps.isDestroyed.asBoolean) {
                        deps.setChatStatus.accept(
                            deps.activity.getString(R.string.draft_model_import_failed, message),
                        )
                    }
                }
            } finally {
                imported?.delete()
                setImportCancellation(null)
                deps.activity.runOnUiThread {
                    endOp()
                    if (!deps.isDestroyed.asBoolean) {
                        deps.updateControls.run()
                        deps.onModelOperationFinished.run()
                    }
                }
            }
        }
    }

    fun clearDraftModel() {
        if (deps.isBusy.asBoolean) return
        val rp = RuntimePreferences(deps.activity)
        val previousDraft = rp.draftModelPath()
        rp.clearDraftModel()
        DraftModelStore.deleteManagedDraftFile(deps.activity.filesDir, previousDraft)
        deps.runtime.detachDraftModel {
            if (deps.isDestroyed.asBoolean) return@detachDraftModel
            deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_cleared))
            deps.updateControls.run()
        }
    }

    fun openExternalDocument(uri: Uri?, projector: Boolean, targetModelId: String?) {
        if (deps.isBusy.asBoolean) return
        beginLoad()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model))
        deps.worker.execute {
            val ext = externalModelStore(deps)
            val store = modelLibraryStore(deps)
            val uriStr = uri?.toString() ?: ""
            var alreadyInLibrary = false
            var alreadyInExt = false
            var rememberedNow = false
            var succeeded = false
            try {
                val snap = store.reconcile(ext)
                alreadyInLibrary = snap.findModelByPathOrUri(uriStr) != null ||
                    snap.findProjectorByPathOrUri(uriStr) != null
                for (e in ext.list()) {
                    if (uriStr == e.uri) {
                        alreadyInExt = true
                        break
                    }
                }
                val targetModel = resolveTargetModel(deps, snap, targetModelId)
                if (projector && targetModel == null) {
                    throw IOException("Open or import a model before its multimodal projector")
                }
                val docUri = uri ?: throw IOException("Missing document URI")
                var displayName = "GGUF"
                var sizeBytes = -1L
                deps.activity.contentResolver.query(
                    docUri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) displayName = cursor.getString(0) ?: displayName
                        if (!cursor.isNull(1)) sizeBytes = cursor.getLong(1)
                    }
                }
                val protectedUris = HashSet(snap.allExternalUris())
                if (ModelImportCoordinator.isContentUri(deps.runtime.loadedModelKey())) {
                    protectedUris.add(deps.runtime.loadedModelKey())
                }
                if (ModelImportCoordinator.isContentUri(deps.runtime.loadedProjectorKey())) {
                    protectedUris.add(deps.runtime.loadedProjectorKey())
                }
                ext.remember(docUri, displayName, projector, protectedUris)
                rememberedNow = true
                val opened = ext.open(docUri)
                val openedSource = ModelFileSource.external(opened)
                if (sizeBytes <= 0L) sizeBytes = openedSource.sizeBytes()
                val summary = openedSource.safeInspectSummary()

                if (!projector) {
                    val existing = snap.findModelByPathOrUri(uriStr)
                    val pairedProj = if (existing != null) {
                        snap.resolveEffectiveProjector(existing)
                    } else {
                        findAutoMatchForSummary(snap, summary)
                    }
                    val projKey = pairedProj?.pathOrUri ?: ""
                    val projName = pairedProj?.displayName ?: ""
                    val projSource = if (projKey.isEmpty()) {
                        ModelFileSource.localFile("")
                    } else {
                        resolveLoadSource(projKey, ext, store, true)
                    }
                    ModelFileSource.validatePair(openedSource, projSource)
                    val loaded = deps.runtime.loadBlocking(
                        openedSource,
                        projSource,
                        uriStr,
                        displayName,
                        projKey,
                        projName,
                        false,
                        ModelRuntime.LoadResultCallback { _, statusText ->
                            deps.activity.runOnUiThread {
                                if (!deps.isDestroyed.asBoolean) {
                                    deps.setChatStatus.accept(statusText)
                                }
                            }
                        },
                    )
                    if (loaded) {
                        store.upsertModel(
                            ModelLibraryStore.Source.EXTERNAL_URI,
                            uriStr,
                            displayName,
                            sizeBytes,
                            summary,
                            System.currentTimeMillis(),
                        )
                        succeeded = true
                        releaseStaleExternalLeases(deps, ext)
                        notifyDefaultContextIfPinned(deps, store.snapshot(), displayName)
                    }
                } else {
                    val target = targetModel
                        ?: throw IOException(
                            "Open or import a model before its multimodal projector",
                        )
                    val modelSource = resolveLoadSource(target.pathOrUri, ext, store, false)
                    val loadTargetNow = deps.runtime.handle() == 0L ||
                        target.pathOrUri == deps.runtime.loadedModelKey()
                    ModelFileSource.validatePair(modelSource, openedSource)
                    if (loadTargetNow) {
                        val loaded = deps.runtime.loadBlocking(
                            modelSource,
                            openedSource,
                            target.pathOrUri,
                            target.displayName,
                            uriStr,
                            displayName,
                            false,
                            ModelRuntime.LoadResultCallback { _, statusText ->
                                deps.activity.runOnUiThread {
                                    if (!deps.isDestroyed.asBoolean) {
                                        deps.setChatStatus.accept(statusText)
                                    }
                                }
                            },
                        )
                        if (loaded) {
                            val savedProj = store.upsertProjector(
                                ModelLibraryStore.Source.EXTERNAL_URI,
                                uriStr,
                                displayName,
                                sizeBytes,
                                summary,
                                System.currentTimeMillis(),
                            )
                            store.setModelProjector(
                                target.id,
                                ModelLibraryStore.ProjectorPreference.EXPLICIT,
                                savedProj.id,
                            )
                            succeeded = true
                            releaseStaleExternalLeases(deps, ext)
                        }
                    } else {
                        val savedProj = store.upsertProjector(
                            ModelLibraryStore.Source.EXTERNAL_URI,
                            uriStr,
                            displayName,
                            sizeBytes,
                            summary,
                            System.currentTimeMillis(),
                        )
                        store.setModelProjector(
                            target.id,
                            ModelLibraryStore.ProjectorPreference.EXPLICIT,
                            savedProj.id,
                        )
                        succeeded = true
                        releaseStaleExternalLeases(deps, ext)
                        val msg = deps.activity.getString(
                            R.string.projector_paired_status,
                            displayName,
                            target.displayName,
                        )
                        deps.activity.runOnUiThread {
                            if (!deps.isDestroyed.asBoolean) deps.setChatStatus.accept(msg)
                        }
                    }
                }
            } catch (e: Throwable) {
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    if (!deps.isDestroyed.asBoolean) {
                        deps.setChatStatus.accept(
                            deps.activity.getString(R.string.status_storage_model_open_failed, message),
                        )
                    }
                }
            } finally {
                if (rememberedNow &&
                    ModelImportCoordinator.shouldForgetFailedExternalUri(
                        succeeded,
                        alreadyInLibrary,
                        alreadyInExt,
                    )
                ) {
                    ext.forget(uriStr)
                }
                releaseStaleExternalLeases(deps, ext)
                deps.activity.runOnUiThread {
                    endLoad()
                    if (!deps.isDestroyed.asBoolean) {
                        deps.updateControls.run()
                        deps.onModelOperationFinished.run()
                    }
                }
            }
        }
    }

}
