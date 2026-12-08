package com.notcherry.lfm3pocket;

import android.app.Activity;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Coordinates GGUF private-storage import, external SAF URI loading, reusable
 * model/projector library operations, Cactus Whistle `.cact` import, and
 * model reload/unload workflows outside {@link MainActivity} (#322).
 */
public final class ModelImportCoordinator {
    static final class Deps {
        final Activity activity;
        final ModelRuntime runtime;
        final ExecutorService worker;
        final Supplier<SharedPreferences> preferences;
        final BooleanSupplier isDestroyed;
        final BooleanSupplier isBusy;
        final Consumer<Boolean> setBusy;
        final Consumer<CharSequence> setChatStatus;
        final Runnable updateControls;
        final Runnable onModelOperationFinished;
        final Runnable onWhistleImported;

        Deps(Activity activity, ModelRuntime runtime, ExecutorService worker,
                Supplier<SharedPreferences> preferences, BooleanSupplier isDestroyed,
                BooleanSupplier isBusy, Consumer<Boolean> setBusy,
                Consumer<CharSequence> setChatStatus, Runnable updateControls,
                Runnable onModelOperationFinished, Runnable onWhistleImported) {
            this.activity = activity;
            this.runtime = runtime;
            this.worker = worker;
            this.preferences = preferences;
            this.isDestroyed = isDestroyed;
            this.isBusy = isBusy;
            this.setBusy = setBusy;
            this.setChatStatus = setChatStatus;
            this.updateControls = updateControls;
            this.onModelOperationFinished = onModelOperationFinished;
            this.onWhistleImported = onWhistleImported;
        }
    }

    private final Deps deps;
    private final AtomicInteger activeOperations = new AtomicInteger();
    private final AtomicInteger activeLoads = new AtomicInteger();
    private final AtomicInteger activeUnloads = new AtomicInteger();
    private volatile AtomicBoolean importCancellation;

    ModelImportCoordinator(Deps deps) {
        this.deps = deps;
    }

    static boolean isContentUri(String value) {
        return value != null && value.startsWith("content:");
    }

    boolean isImporting() {
        return importCancellation != null;
    }

    boolean isLoadingModel() {
        return activeLoads.get() > 0;
    }

    boolean isUnloadingModel() {
        return activeUnloads.get() > 0;
    }

    boolean isBusy() {
        return activeOperations.get() > 0 || importCancellation != null;
    }

    private void beginOp() {
        activeOperations.incrementAndGet();
        deps.setBusy.accept(true);
    }

    private void endOp() {
        if (activeOperations.decrementAndGet() < 0) activeOperations.set(0);
        deps.setBusy.accept(false);
    }

    private void beginLoad() {
        activeLoads.incrementAndGet();
        beginOp();
    }

    private void endLoad() {
        if (activeLoads.decrementAndGet() < 0) activeLoads.set(0);
        endOp();
    }

    private void beginUnload() {
        activeUnloads.incrementAndGet();
        beginOp();
    }

    private void endUnload() {
        if (activeUnloads.decrementAndGet() < 0) activeUnloads.set(0);
        endOp();
    }

    private ModelLibraryStore libraryStore() {
        return new ModelLibraryStore(deps.preferences.get());
    }

    private ExternalModelStore externalStore() {
        return ((Lfm3PocketApplication) deps.activity.getApplication()).externalModels();
    }

    ModelLibraryStore.Snapshot librarySnapshot() {
        return libraryStore().snapshot();
    }

    private ModelLibraryStore.Snapshot reconciledSnapshot() {
        return libraryStore().reconcile(externalStore());
    }

    static boolean shouldForgetFailedExternalUri(boolean succeeded, boolean alreadyInLibrary,
                                                 boolean alreadyInExternalStore) {
        return !succeeded && !alreadyInLibrary && !alreadyInExternalStore;
    }

    static final class UiState {
        final ModelLibraryStore.Snapshot snapshot;
        final String activeModelKey;
        final String modelLabel;
        final String projectorLabel;

        UiState(ModelLibraryStore.Snapshot snapshot, String activeModelKey,
                String modelLabel, String projectorLabel) {
            this.snapshot = snapshot;
            this.activeModelKey = activeModelKey;
            this.modelLabel = modelLabel;
            this.projectorLabel = projectorLabel;
        }
    }

    UiState currentUiState(boolean modelReady, boolean modelLoading) {
        ModelLibraryStore.Snapshot snap = librarySnapshot();
        ModelLibraryStore.SavedModel defaultModel = snap.defaultModel();
        SharedPreferences prefs = deps.preferences.get();
        String activeModelKey = (modelReady || modelLoading) && !deps.runtime.loadedModelKey().isEmpty()
                ? deps.runtime.loadedModelKey()
                : (defaultModel != null ? defaultModel.pathOrUri : prefs.getString("model", ""));
        String modelLabel;
        if (modelReady && !deps.runtime.loadedModelName().isEmpty()) {
            modelLabel = deps.runtime.loadedModelName();
        } else if (defaultModel != null) {
            modelLabel = defaultModel.displayName;
        } else {
            modelLabel = activeModelKey.isEmpty() ? ""
                    : prefs.getString("model_name", new File(activeModelKey).getName());
        }
        String projectorLabel;
        if (modelReady) {
            projectorLabel = deps.runtime.loadedProjectorName();
        } else if (defaultModel != null) {
            ModelLibraryStore.SavedProjector eff = snap.resolveEffectiveProjector(defaultModel);
            projectorLabel = eff == null ? "" : eff.displayName;
        } else {
            String projector = prefs.getString("mmproj", "");
            projectorLabel = projector.isEmpty() ? ""
                    : prefs.getString("projector_name", new File(projector).getName());
        }
        return new UiState(snap, activeModelKey, modelLabel, projectorLabel);
    }

    boolean loadDefaultOnStartup() {
        ModelLibraryStore.Snapshot lib = librarySnapshot();
        ModelLibraryStore.SavedModel defaultModel = lib.defaultModel();
        String previous = defaultModel != null ? defaultModel.pathOrUri
                : deps.preferences.get().getString("model", "");
        ModelLibraryStore.SavedProjector defaultProj = defaultModel != null
                ? lib.resolveEffectiveProjector(defaultModel) : null;
        String defaultMmproj = defaultProj != null ? defaultProj.pathOrUri
                : deps.preferences.get().getString("mmproj", "");
        if (!previous.isEmpty() && (isContentUri(previous) || new File(previous).isFile())) {
            loadSelectedModel(previous, defaultMmproj);
            return true;
        }
        // Reconcile any legacy ExternalModelStore entries off the UI thread.
        deps.worker.execute(() -> {
            ModelLibraryStore.Snapshot reconciled = reconciledSnapshot();
            if (!reconciled.models.isEmpty()) {
                deps.activity.runOnUiThread(() -> {
                    if (!deps.isDestroyed.getAsBoolean()) deps.updateControls.run();
                });
            }
        });
        return false;
    }

    boolean cancelImportIfActive() {
        AtomicBoolean active = importCancellation;
        if (active == null) return false;
        active.set(true);
        deps.setChatStatus.accept("Cancelling import...");
        return true;
    }

    void cancelOnDestroy() {
        AtomicBoolean active = importCancellation;
        if (active != null) active.set(true);
    }

    void reloadSelectedModel() {
        if (deps.isBusy.getAsBoolean()) return;
        ModelLibraryStore.Snapshot snap = librarySnapshot();
        String loadedKey = deps.runtime.loadedModelKey();
        ModelLibraryStore.SavedModel target = loadedKey.isEmpty()
                ? snap.defaultModel()
                : snap.findModelByPathOrUri(loadedKey);
        if (target == null) target = snap.defaultModel();
        if (target != null) {
            loadSavedModel(target.id);
            return;
        }
        SharedPreferences prefs = deps.preferences.get();
        String model = prefs.getString("model", "");
        if (!model.isEmpty()) loadSelectedModel(model, prefs.getString("mmproj", ""));
    }

    void unloadSelectedModel() {
        if (deps.isBusy.getAsBoolean() || deps.runtime.handle() == 0L) return;
        beginUnload();
        deps.setChatStatus.accept("Unloading model...");
        deps.updateControls.run();
        deps.runtime.unload("user", () -> {
            endUnload();
            if (deps.isDestroyed.getAsBoolean()) return;
            deps.setChatStatus.accept("Model unloaded. Selected files remain available for reload.");
            deps.updateControls.run();
        });
    }

    void loadSavedModel(String modelId) {
        if (deps.isBusy.getAsBoolean() || modelId == null || modelId.isEmpty()) return;
        ModelLibraryStore.Snapshot snap = librarySnapshot();
        ModelLibraryStore.SavedModel model = snap.findModelById(modelId);
        if (model == null) return;
        ModelLibraryStore.SavedProjector proj = snap.resolveEffectiveProjector(model);
        String projKey = proj == null ? "" : proj.pathOrUri;
        String projName = proj == null ? "" : proj.displayName;
        loadModelPair(model.pathOrUri, model.displayName, projKey, projName, model.id);
    }

    void setModelProjector(String modelId, ModelLibraryStore.ProjectorPreference pref, String projectorId) {
        if (deps.isBusy.getAsBoolean() || modelId == null || modelId.isEmpty()) return;
        ModelLibraryStore store = libraryStore();
        ModelLibraryStore.Snapshot before = store.snapshot();
        ModelLibraryStore.SavedModel target = before.findModelById(modelId);
        if (target == null) return;

        ModelLibraryStore.Snapshot after = store.setModelProjector(modelId, pref, projectorId);
        ModelLibraryStore.SavedModel updated = after.findModelById(modelId);
        ModelLibraryStore.SavedProjector effective = after.resolveEffectiveProjector(updated);
        boolean isActive = deps.runtime.handle() != 0L
                && target.pathOrUri.equals(deps.runtime.loadedModelKey());
        if (isActive) {
            String projKey = effective == null ? "" : effective.pathOrUri;
            String projName = effective == null ? "" : effective.displayName;
            loadModelPair(target.pathOrUri, target.displayName, projKey, projName, target.id);
            return;
        }
        String msg = effective == null
                ? deps.activity.getString(R.string.projector_set_text_only, target.displayName)
                : deps.activity.getString(R.string.projector_paired_status,
                        effective.displayName, target.displayName);
        deps.setChatStatus.accept(msg);
        deps.updateControls.run();
    }

    void setStartupDefaultModel(String modelId) {
        if (modelId == null || modelId.isEmpty()) return;
        ModelLibraryStore store = libraryStore();
        ModelLibraryStore.Snapshot snap = store.setDefaultModel(modelId);
        ModelLibraryStore.SavedModel def = snap.defaultModel();
        if (def != null) {
            deps.setChatStatus.accept(deps.activity.getString(
                    R.string.startup_default_updated, def.displayName));
        }
        deps.updateControls.run();
    }

    void setStartupDefaultMode(ModelLibraryStore.StartupDefaultMode mode) {
        ModelLibraryStore store = libraryStore();
        store.setStartupDefaultMode(mode, deps.runtime.loadedModelKey());
        deps.setChatStatus.accept(deps.activity.getString(
                mode == ModelLibraryStore.StartupDefaultMode.LAST_LOADED
                        ? R.string.startup_mode_status_last_loaded
                        : R.string.startup_mode_status_pinned));
        deps.updateControls.run();
    }

    void removeSavedModel(String modelId) {
        if (deps.isBusy.getAsBoolean() || modelId == null || modelId.isEmpty()) return;
        ModelLibraryStore store = libraryStore();
        ExternalModelStore ext = externalStore();
        ModelLibraryStore.Snapshot snap = store.snapshot();
        ModelLibraryStore.SavedModel target = snap.findModelById(modelId);
        if (target == null) return;

        boolean isActive = deps.runtime.handle() != 0L
                && target.pathOrUri.equals(deps.runtime.loadedModelKey());
        if (isActive) {
            beginUnload();
            deps.setChatStatus.accept("Unloading model...");
            deps.updateControls.run();
            deps.runtime.unload("user", () -> {
                finishRemoveModel(store, ext, modelId);
                endUnload();
                if (!deps.isDestroyed.getAsBoolean()) {
                    deps.updateControls.run();
                }
            });
            return;
        }
        finishRemoveModel(store, ext, modelId);
        deps.updateControls.run();
    }

    private void finishRemoveModel(ModelLibraryStore store, ExternalModelStore ext, String modelId) {
        ModelLibraryStore.SavedModel removed = store.removeModel(modelId);
        if (removed == null) return;
        if (removed.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            ext.forget(removed.pathOrUri);
        } else {
            deleteImportedModel(removed.pathOrUri);
        }
        deps.setChatStatus.accept(deps.activity.getString(
                R.string.removed_from_library, removed.displayName));
    }

    void removeSavedProjector(String projectorId) {
        if (deps.isBusy.getAsBoolean() || projectorId == null || projectorId.isEmpty()) return;
        ModelLibraryStore store = libraryStore();
        ExternalModelStore ext = externalStore();
        boolean activeUsedProjector = deps.runtime.handle() != 0L
                && deps.runtime.loadedProjectorKey() != null
                && !deps.runtime.loadedProjectorKey().isEmpty();
        ModelLibraryStore.SavedProjector target = store.snapshot().findProjectorById(projectorId);
        if (target == null) return;
        boolean needReloadTextOnly = activeUsedProjector
                && target.pathOrUri.equals(deps.runtime.loadedProjectorKey());
        String activeModelId = "";
        if (needReloadTextOnly) {
            ModelLibraryStore.SavedModel activeModel =
                    store.snapshot().findModelByPathOrUri(deps.runtime.loadedModelKey());
            if (activeModel != null) activeModelId = activeModel.id;
        }

        ModelLibraryStore.SavedProjector removed = store.removeProjector(projectorId);
        if (removed == null) return;
        if (removed.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            ext.forget(removed.pathOrUri);
        } else {
            deleteImportedModel(removed.pathOrUri);
        }

        if (needReloadTextOnly && !activeModelId.isEmpty()) {
            loadSavedModel(activeModelId);
            return;
        }
        deps.setChatStatus.accept(deps.activity.getString(
                R.string.removed_from_library, removed.displayName));
        deps.updateControls.run();
    }

    void importPickedGguf(Uri uri, boolean isProjector) {
        importPickedGguf(uri, isProjector, "");
    }

    void importPickedGguf(Uri uri, boolean isProjector, String targetModelId) {
        beginLoad();
        deps.updateControls.run();
        deps.setChatStatus.accept(isProjector
                ? "Importing projector into private storage..."
                : deps.activity.getString(R.string.importing_model));
        AtomicBoolean cancellation = new AtomicBoolean();
        importCancellation = cancellation;
        deps.updateControls.run();
        deps.worker.execute(() -> {
            File imported = null;
            try {
                ModelLibraryStore store = libraryStore();
                ExternalModelStore ext = externalStore();
                ModelLibraryStore.Snapshot snap = store.reconcile(ext);
                ModelLibraryStore.SavedModel targetModel = resolveTargetModel(snap, targetModelId);
                if (isProjector && targetModel == null) {
                    throw new IOException("Import a model before its multimodal projector");
                }
                long expected = -1;
                String importedName = isProjector ? "Imported Projector" : "Imported GGUF";
                try (Cursor cursor = deps.activity.getContentResolver().query(uri,
                        new String[] { OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME },
                        null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) expected = cursor.getLong(0);
                        if (!cursor.isNull(1)) importedName = cursor.getString(1);
                    }
                }
                imported = new ModelImporter(new File(deps.activity.getFilesDir(), "models")).importFile(
                        () -> deps.activity.getContentResolver().openInputStream(uri), expected, cancellation,
                        bytes -> deps.activity.runOnUiThread(() -> {
                            if (!deps.isDestroyed.getAsBoolean() && !cancellation.get()) {
                                deps.setChatStatus.accept("Importing GGUF: " + (bytes / 1024 / 1024)
                                        + " MiB. Stop to cancel.");
                            }
                        }));
                if (cancellation.get()) throw new IOException("Import cancelled");
                GgufSelection.MetadataSummary summary = safeInspectSummary(imported);

                if (!isProjector) {
                    String modelPath = imported.getAbsolutePath();
                    ModelFileSource modelSource = ModelFileSource.localFile(modelPath);
                    ModelLibraryStore.SavedProjector autoProj =
                            findAutoMatchForSummary(snap, summary);
                    String projKey = autoProj == null ? "" : autoProj.pathOrUri;
                    String projName = autoProj == null ? "" : autoProj.displayName;
                    ModelFileSource projSource = projKey.isEmpty()
                            ? ModelFileSource.localFile("")
                            : resolveLoadSource(projKey, ext, store, true);
                    boolean loaded = deps.runtime.loadBlocking(modelSource, projSource,
                            modelPath, importedName, projKey, projName, false,
                            (ModelRuntime.LoadResultCallback) (ok, statusText) ->
                                    deps.activity.runOnUiThread(() -> {
                                        if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(statusText);
                                    }));
                    if (loaded) {
                        store.upsertModel(ModelLibraryStore.Source.IMPORTED, modelPath,
                                importedName, imported.length(), summary, System.currentTimeMillis());
                        releaseStaleExternalLeases(ext);
                        notifyDefaultContextIfPinned(store.snapshot(), importedName);
                        imported = null;
                    }
                } else {
                    String projPath = imported.getAbsolutePath();
                    ModelFileSource projSource = ModelFileSource.localFile(projPath);
                    ModelFileSource targetSource = resolveLoadSource(targetModel.pathOrUri, ext, store, false);
                    boolean loadTargetNow = deps.runtime.handle() == 0L
                            || targetModel.pathOrUri.equals(deps.runtime.loadedModelKey());
                    if (loadTargetNow) {
                        boolean loaded = deps.runtime.loadBlocking(targetSource, projSource,
                                targetModel.pathOrUri, targetModel.displayName,
                                projPath, importedName, false,
                                (ModelRuntime.LoadResultCallback) (ok, statusText) ->
                                        deps.activity.runOnUiThread(() -> {
                                            if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(statusText);
                                        }));
                        if (loaded) {
                            ModelLibraryStore.SavedProjector savedProj = store.upsertProjector(
                                    ModelLibraryStore.Source.IMPORTED, projPath, importedName,
                                    imported.length(), summary, System.currentTimeMillis());
                            store.setModelProjector(targetModel.id,
                                    ModelLibraryStore.ProjectorPreference.EXPLICIT, savedProj.id);
                            releaseStaleExternalLeases(ext);
                            imported = null;
                        }
                    } else {
                        ModelFileSource.validatePair(targetSource, projSource);
                        ModelLibraryStore.SavedProjector savedProj = store.upsertProjector(
                                ModelLibraryStore.Source.IMPORTED, projPath, importedName,
                                imported.length(), summary, System.currentTimeMillis());
                        store.setModelProjector(targetModel.id,
                                ModelLibraryStore.ProjectorPreference.EXPLICIT, savedProj.id);
                        releaseStaleExternalLeases(ext);
                        imported = null;
                        final String msg = deps.activity.getString(
                                R.string.projector_paired_status, importedName, targetModel.displayName);
                        deps.activity.runOnUiThread(() -> {
                            if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(msg);
                        });
                    }
                }
            } catch (Throwable e) {
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                deps.activity.runOnUiThread(() -> {
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.setChatStatus.accept("Import failed: " + message);
                    }
                });
            } finally {
                if (imported != null) imported.delete();
                importCancellation = null;
                deps.activity.runOnUiThread(() -> {
                    endLoad();
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.updateControls.run();
                        deps.onModelOperationFinished.run();
                    }
                });
            }
        });
    }

    void importDraftGguf(Uri uri) {
        if (deps.isBusy.getAsBoolean() || uri == null) return;
        beginOp();
        deps.updateControls.run();
        deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_importing));
        AtomicBoolean cancellation = new AtomicBoolean();
        importCancellation = cancellation;
        deps.updateControls.run();
        deps.worker.execute(() -> {
            File imported = null;
            try {
                RuntimePreferences rp = new RuntimePreferences(deps.activity);
                String previousDraft = rp.draftModelPath();
                long expected = -1;
                String importedName = "Draft GGUF";
                try (Cursor cursor = deps.activity.getContentResolver().query(uri,
                        new String[] { OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME },
                        null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) expected = cursor.getLong(0);
                        if (!cursor.isNull(1)) importedName = cursor.getString(1);
                    }
                }
                imported = new ModelImporter(new File(deps.activity.getFilesDir(), "models")).importFile(
                        () -> deps.activity.getContentResolver().openInputStream(uri), expected, cancellation,
                        bytes -> deps.activity.runOnUiThread(() -> {
                            if (!deps.isDestroyed.getAsBoolean() && !cancellation.get()) {
                                deps.setChatStatus.accept(deps.activity.getString(
                                        R.string.draft_model_importing_progress, bytes / 1024 / 1024));
                            }
                        }));
                if (cancellation.get()) throw new IOException("Import cancelled");
                String newPath = imported.getAbsolutePath();
                String activeLabel = "";
                boolean modelLoaded = deps.runtime.handle() != 0L;
                if (modelLoaded) {
                    // Validate compatibility against the loaded target BEFORE persisting preferences
                    // or deleting the previous working draft so an incompatible file never clobbers it.
                    activeLabel = deps.runtime.attachDraftModelBlocking(newPath);
                    if (activeLabel == null || activeLabel.isEmpty()) {
                        // Restore previous draft if one was configured; `imported` is deleted in finally.
                        if (previousDraft != null && !previousDraft.isEmpty() && new File(previousDraft).isFile()) {
                            deps.runtime.attachDraftModelBlocking(previousDraft);
                        }
                        deps.activity.runOnUiThread(() -> {
                            if (!deps.isDestroyed.getAsBoolean()) {
                                deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_incompatible));
                            }
                        });
                        return;
                    }
                }
                rp.setDraftModel(newPath, importedName);
                deleteImportedModel(previousDraft);
                imported = null;
                final String finalName = importedName;
                final String finalLabel = activeLabel;
                final boolean wasLoaded = modelLoaded;
                deps.activity.runOnUiThread(() -> {
                    if (deps.isDestroyed.getAsBoolean()) return;
                    if (!wasLoaded) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_saved_pending, finalName));
                    } else {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_loaded, finalName, finalLabel));
                    }
                });
            } catch (Throwable e) {
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                deps.activity.runOnUiThread(() -> {
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_import_failed, message));
                    }
                });
            } finally {
                if (imported != null) imported.delete();
                importCancellation = null;
                deps.activity.runOnUiThread(() -> {
                    endOp();
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.updateControls.run();
                        deps.onModelOperationFinished.run();
                    }
                });
            }
        });
    }

    void clearDraftModel() {
        if (deps.isBusy.getAsBoolean()) return;
        RuntimePreferences rp = new RuntimePreferences(deps.activity);
        String previousDraft = rp.draftModelPath();
        rp.clearDraftModel();
        deleteImportedModel(previousDraft);
        deps.runtime.detachDraftModel(() -> {
            if (deps.isDestroyed.getAsBoolean()) return;
            deps.setChatStatus.accept(deps.activity.getString(R.string.draft_model_cleared));
            deps.updateControls.run();
        });
    }

    void openExternalDocument(Uri uri, boolean projector) {
        openExternalDocument(uri, projector, "");
    }

    void openExternalDocument(Uri uri, boolean projector, String targetModelId) {
        beginLoad();
        deps.updateControls.run();
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model));
        deps.worker.execute(() -> {
            ExternalModelStore ext = externalStore();
            ModelLibraryStore store = libraryStore();
            String uriStr = uri == null ? "" : uri.toString();
            boolean alreadyInLibrary = false;
            boolean alreadyInExt = false;
            boolean rememberedNow = false;
            boolean succeeded = false;
            try {
                ModelLibraryStore.Snapshot snap = store.reconcile(ext);
                alreadyInLibrary = snap.findModelByPathOrUri(uriStr) != null
                        || snap.findProjectorByPathOrUri(uriStr) != null;
                for (ExternalModelStore.Entry e : ext.list()) {
                    if (uriStr.equals(e.uri)) {
                        alreadyInExt = true;
                        break;
                    }
                }
                ModelLibraryStore.SavedModel targetModel = resolveTargetModel(snap, targetModelId);
                if (projector && targetModel == null) {
                    throw new IOException("Open or import a model before its multimodal projector");
                }
                String displayName = "GGUF";
                long sizeBytes = -1L;
                try (Cursor cursor = deps.activity.getContentResolver().query(uri,
                        new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE },
                        null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) displayName = cursor.getString(0);
                        if (!cursor.isNull(1)) sizeBytes = cursor.getLong(1);
                    }
                }
                HashSet<String> protectedUris = new HashSet<>(snap.allExternalUris());
                if (isContentUri(deps.runtime.loadedModelKey())) protectedUris.add(deps.runtime.loadedModelKey());
                if (isContentUri(deps.runtime.loadedProjectorKey())) protectedUris.add(deps.runtime.loadedProjectorKey());
                ext.remember(uri, displayName, projector, protectedUris);
                rememberedNow = true;
                ExternalModelStore.Opened opened = ext.open(uri);
                ModelFileSource openedSource = ModelFileSource.external(opened);
                if (sizeBytes <= 0L) sizeBytes = openedSource.sizeBytes();
                GgufSelection.MetadataSummary summary = openedSource.safeInspectSummary();

                if (!projector) {
                    ModelLibraryStore.SavedModel existing = snap.findModelByPathOrUri(uriStr);
                    ModelLibraryStore.SavedProjector pairedProj = existing != null
                            ? snap.resolveEffectiveProjector(existing)
                            : findAutoMatchForSummary(snap, summary);
                    String projKey = pairedProj == null ? "" : pairedProj.pathOrUri;
                    String projName = pairedProj == null ? "" : pairedProj.displayName;
                    ModelFileSource projSource = projKey.isEmpty()
                            ? ModelFileSource.localFile("")
                            : resolveLoadSource(projKey, ext, store, true);
                    ModelFileSource.validatePair(openedSource, projSource);
                    boolean loaded = deps.runtime.loadBlocking(openedSource, projSource,
                            uriStr, displayName, projKey, projName, false,
                            (ModelRuntime.LoadResultCallback) (ok, statusText) ->
                                    deps.activity.runOnUiThread(() -> {
                                        if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(statusText);
                                    }));
                    if (loaded) {
                        store.upsertModel(ModelLibraryStore.Source.EXTERNAL_URI, uriStr,
                                displayName, sizeBytes, summary, System.currentTimeMillis());
                        succeeded = true;
                        releaseStaleExternalLeases(ext);
                        notifyDefaultContextIfPinned(store.snapshot(), displayName);
                    }
                } else {
                    ModelFileSource modelSource = resolveLoadSource(targetModel.pathOrUri, ext, store, false);
                    boolean loadTargetNow = deps.runtime.handle() == 0L
                            || targetModel.pathOrUri.equals(deps.runtime.loadedModelKey());
                    ModelFileSource.validatePair(modelSource, openedSource);
                    if (loadTargetNow) {
                        boolean loaded = deps.runtime.loadBlocking(modelSource, openedSource,
                                targetModel.pathOrUri, targetModel.displayName,
                                uriStr, displayName, false,
                                (ModelRuntime.LoadResultCallback) (ok, statusText) ->
                                        deps.activity.runOnUiThread(() -> {
                                            if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(statusText);
                                        }));
                        if (loaded) {
                            ModelLibraryStore.SavedProjector savedProj = store.upsertProjector(
                                    ModelLibraryStore.Source.EXTERNAL_URI, uriStr, displayName,
                                    sizeBytes, summary, System.currentTimeMillis());
                            store.setModelProjector(targetModel.id,
                                    ModelLibraryStore.ProjectorPreference.EXPLICIT, savedProj.id);
                            succeeded = true;
                            releaseStaleExternalLeases(ext);
                        }
                    } else {
                        ModelLibraryStore.SavedProjector savedProj = store.upsertProjector(
                                ModelLibraryStore.Source.EXTERNAL_URI, uriStr, displayName,
                                sizeBytes, summary, System.currentTimeMillis());
                        store.setModelProjector(targetModel.id,
                                ModelLibraryStore.ProjectorPreference.EXPLICIT, savedProj.id);
                        succeeded = true;
                        releaseStaleExternalLeases(ext);
                        final String msg = deps.activity.getString(
                                R.string.projector_paired_status, displayName, targetModel.displayName);
                        deps.activity.runOnUiThread(() -> {
                            if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(msg);
                        });
                    }
                }
            } catch (Throwable e) {
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                deps.activity.runOnUiThread(() -> {
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.setChatStatus.accept("Could not open storage model: " + message);
                    }
                });
            } finally {
                if (rememberedNow && shouldForgetFailedExternalUri(succeeded, alreadyInLibrary, alreadyInExt)) {
                    ext.forget(uriStr);
                }
                releaseStaleExternalLeases(ext);
                deps.activity.runOnUiThread(() -> {
                    endLoad();
                    if (!deps.isDestroyed.getAsBoolean()) {
                        deps.updateControls.run();
                        deps.onModelOperationFinished.run();
                    }
                });
            }
        });
    }

    void importWhistleModel(Uri uri) {
        beginOp();
        deps.updateControls.run();
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model));
        deps.worker.execute(() -> {
            File dest = null;
            try {
                String name = "whistle.cact";
                try (Cursor cursor = deps.activity.getContentResolver().query(uri,
                        new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                        String display = cursor.getString(0);
                        if (display != null && !display.trim().isEmpty()) {
                            name = new File(display.trim()).getName();
                        }
                    }
                } catch (Exception ignored) { }
                File dir = new File(deps.activity.getFilesDir(), "cactus");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("Cannot create Cactus model directory");
                }
                dest = new File(dir, name);
                File temp = new File(dir, name + ".partial");
                try (InputStream in = deps.activity.getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(temp)) {
                    if (in == null) throw new IOException("Cannot read the selected document");
                    byte[] buffer = new byte[1024 * 64];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    out.getFD().sync();
                }
                Files.move(temp.toPath(), dest.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                File saved = dest;
                deps.activity.runOnUiThread(() -> {
                    endOp();
                    if (deps.isDestroyed.getAsBoolean()) return;
                    CactusWhistleBridge.resetLoadedModel();
                    new RuntimePreferences(deps.activity).setCactusWhistleModelPath(saved.getAbsolutePath());
                    if (deps.runtime != null) deps.runtime.refreshVoiceAvailability();
                    deps.onWhistleImported.run();
                    deps.setChatStatus.accept(saved.getName() + " selected for Cactus Whistle STT.");
                    deps.updateControls.run();
                });
            } catch (Throwable e) {
                if (dest != null) dest.delete();
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                deps.activity.runOnUiThread(() -> {
                    endOp();
                    if (deps.isDestroyed.getAsBoolean()) return;
                    deps.setChatStatus.accept("Could not import Whistle model: " + message);
                    deps.updateControls.run();
                });
            }
        });
    }

    void importTsttModel(Uri uri) {
        beginOp();
        deps.updateControls.run();
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model));
        deps.worker.execute(() -> {
            File dest = null;
            try {
                String name = "model.tstt";
                try (Cursor cursor = deps.activity.getContentResolver().query(uri,
                        new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                        String display = cursor.getString(0);
                        if (display != null && !display.trim().isEmpty()) {
                            name = new File(display.trim()).getName();
                        }
                    }
                } catch (Exception ignored) { }
                File dir = new File(deps.activity.getFilesDir(), "tstt");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("Cannot create tstt model directory");
                }
                dest = new File(dir, name);
                File temp = new File(dir, name + ".partial");
                try (InputStream in = deps.activity.getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(temp)) {
                    if (in == null) throw new IOException("Cannot read the selected document");
                    byte[] buffer = new byte[1024 * 64];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    out.getFD().sync();
                }
                TsttBridge.resetLoadedModel();
                Files.move(temp.toPath(), dest.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                File saved = dest;
                deps.activity.runOnUiThread(() -> {
                    endOp();
                    if (deps.isDestroyed.getAsBoolean()) return;
                    TsttBridge.resetLoadedModel();
                    new RuntimePreferences(deps.activity).setTsttModelPath(saved.getAbsolutePath());
                    if (deps.runtime != null) deps.runtime.refreshVoiceAvailability();
                    deps.onWhistleImported.run();
                    deps.setChatStatus.accept(saved.getName() + " selected for tstt STT.");
                    deps.updateControls.run();
                });
            } catch (Throwable e) {
                if (dest != null) dest.delete();
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                deps.activity.runOnUiThread(() -> {
                    endOp();
                    if (deps.isDestroyed.getAsBoolean()) return;
                    deps.setChatStatus.accept("Could not import tstt model: " + message);
                    deps.updateControls.run();
                });
            }
        });
    }

    void loadSelectedModel(String model, String projector) {
        ModelLibraryStore.Snapshot snap = librarySnapshot();
        ModelLibraryStore.SavedModel found = snap.findModelByPathOrUri(model);
        if (found != null && (projector == null || projector.isEmpty())) {
            ModelLibraryStore.SavedProjector eff = snap.resolveEffectiveProjector(found);
            String projKey = eff == null ? "" : eff.pathOrUri;
            String projName = eff == null ? "" : eff.displayName;
            loadModelPair(found.pathOrUri, found.displayName, projKey, projName, found.id);
            return;
        }
        String modelName = found != null ? found.displayName
                : deps.preferences.get().getString("model_name", new File(model).getName());
        ModelLibraryStore.SavedProjector projEntry = projector == null || projector.isEmpty()
                ? null : snap.findProjectorByPathOrUri(projector);
        String projName = projEntry != null ? projEntry.displayName
                : (projector == null || projector.isEmpty() ? ""
                : deps.preferences.get().getString("projector_name", new File(projector).getName()));
        loadModelPair(model, modelName, projector == null ? "" : projector, projName,
                found == null ? "" : found.id);
    }

    private void loadModelPair(String modelKey, String modelName, String projectorKey,
                               String projectorName, String libraryModelId) {
        final String targetModel = modelKey == null ? "" : modelKey;
        final String targetProjector = projectorKey == null ? "" : projectorKey;
        if (targetModel.isEmpty()) return;
        if (isContentUri(targetModel) || isContentUri(targetProjector)) {
            beginLoad();
            deps.updateControls.run();
            deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model));
            deps.worker.execute(() -> {
                ExternalModelStore ext = externalStore();
                ModelLibraryStore store = libraryStore();
                try {
                    store.reconcile(ext);
                    ModelFileSource modelSource = resolveLoadSource(targetModel, ext, store, false);
                    ModelFileSource projectorSource = targetProjector.isEmpty()
                            ? ModelFileSource.localFile("")
                            : resolveLoadSource(targetProjector, ext, store, true);
                    boolean ok = deps.runtime.loadBlocking(modelSource, projectorSource,
                            targetModel, modelName, targetProjector, projectorName, false,
                            (ModelRuntime.LoadResultCallback) (loadedOk, statusText) ->
                                    deps.activity.runOnUiThread(() -> {
                                        if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(statusText);
                                    }));
                    if (ok) {
                        if (libraryModelId != null && !libraryModelId.isEmpty()) {
                            store.markModelLoaded(libraryModelId, System.currentTimeMillis());
                        }
                        releaseStaleExternalLeases(ext);
                        notifyDefaultContextIfPinned(store.snapshot(), modelName);
                    } else {
                        releaseStaleExternalLeases(ext);
                        if (!deps.isDestroyed.getAsBoolean()) {
                            deps.activity.runOnUiThread(() ->
                                    deps.setChatStatus.accept("Could not load the selected storage model."));
                        }
                    }
                } catch (Throwable e) {
                    releaseStaleExternalLeases(ext);
                    final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                    deps.activity.runOnUiThread(() -> {
                        if (!deps.isDestroyed.getAsBoolean()) {
                            deps.setChatStatus.accept("Could not open storage model: " + message);
                        }
                    });
                } finally {
                    deps.activity.runOnUiThread(() -> {
                        endLoad();
                        if (!deps.isDestroyed.getAsBoolean()) {
                            deps.updateControls.run();
                            deps.onModelOperationFinished.run();
                        }
                    });
                }
            });
            return;
        }
        beginLoad();
        deps.updateControls.run();
        deps.setChatStatus.accept(deps.activity.getString(R.string.loading_model));
        deps.runtime.load(targetModel, targetProjector, targetModel, modelName,
                targetProjector, projectorName, false,
                (ModelRuntime.LoadResultCallback) (ok, statusText) -> {
                    String finalStatus = statusText;
                    if (ok && libraryModelId != null && !libraryModelId.isEmpty()) {
                        ModelLibraryStore store = libraryStore();
                        store.markModelLoaded(libraryModelId, System.currentTimeMillis());
                        String pinnedMsg = pinnedDefaultStatusOrNull(store.snapshot(), modelName);
                        if (pinnedMsg != null) finalStatus = pinnedMsg;
                    }
                    endLoad();
                    if (deps.isDestroyed.getAsBoolean()) return;
                    deps.setChatStatus.accept(finalStatus);
                    deps.updateControls.run();
                    deps.onModelOperationFinished.run();
                });
    }

    private String pinnedDefaultStatusOrNull(ModelLibraryStore.Snapshot snap, String loadedName) {
        if (snap.startupDefaultMode != ModelLibraryStore.StartupDefaultMode.PINNED) return null;
        ModelLibraryStore.SavedModel def = snap.defaultModel();
        if (def == null || def.displayName.equals(loadedName)) return null;
        return deps.activity.getString(
                R.string.loaded_with_pinned_default_status, loadedName, def.displayName);
    }

    private void notifyDefaultContextIfPinned(ModelLibraryStore.Snapshot snap, String loadedName) {
        String msg = pinnedDefaultStatusOrNull(snap, loadedName);
        if (msg == null) return;
        deps.activity.runOnUiThread(() -> {
            if (!deps.isDestroyed.getAsBoolean()) deps.setChatStatus.accept(msg);
        });
    }

    private ModelLibraryStore.SavedModel resolveTargetModel(ModelLibraryStore.Snapshot snap,
                                                            String explicitModelId) {
        if (explicitModelId != null && !explicitModelId.isEmpty()) {
            ModelLibraryStore.SavedModel m = snap.findModelById(explicitModelId);
            if (m != null) return m;
        }
        String loadedKey = deps.runtime.loadedModelKey();
        if (loadedKey != null && !loadedKey.isEmpty()) {
            ModelLibraryStore.SavedModel loaded = snap.findModelByPathOrUri(loadedKey);
            if (loaded != null) return loaded;
        }
        return snap.defaultModel();
    }

    private static ModelLibraryStore.SavedProjector findAutoMatchForSummary(
            ModelLibraryStore.Snapshot snap, GgufSelection.MetadataSummary modelSummary) {
        if (modelSummary == null || modelSummary.familyId.isEmpty()) return null;
        List<ModelLibraryStore.SavedProjector> sorted = new java.util.ArrayList<>(snap.projectors);
        sorted.sort((a, b) -> Long.compare(b.addedAt, a.addedAt));
        for (ModelLibraryStore.SavedProjector p : sorted) {
            if (GgufSelection.isCompatible(modelSummary.familyId, modelSummary.embeddingDim,
                    p.familyId, p.embeddingDim)) {
                return p;
            }
        }
        return null;
    }

    private static GgufSelection.MetadataSummary safeInspectSummary(File file) {
        try {
            return file != null && file.isFile() ? GgufSelection.inspectSummary(file) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void releaseStaleExternalLeases(ExternalModelStore store) {
        HashSet<String> active = new HashSet<>();
        String loadedModel = deps.runtime.loadedModelKey();
        String loadedProjector = deps.runtime.loadedProjectorKey();
        if (isContentUri(loadedModel)) active.add(loadedModel);
        if (isContentUri(loadedProjector)) active.add(loadedProjector);
        store.releaseExcept(active);
    }

    private ModelFileSource resolveLoadSource(String stored, ExternalModelStore store,
                                              ModelLibraryStore library, boolean isProjector) throws IOException {
        if (isContentUri(stored)) {
            ModelFileSource source = ModelFileSource.external(store.open(Uri.parse(stored)));
            if (library != null) {
                library.backfillMetadataIfMissing(stored, isProjector,
                        source.sizeBytes(), source.safeInspectSummary());
            }
            return source;
        }
        if (stored == null || stored.isEmpty() || !new File(stored).isFile()) {
            throw new IOException("Selected model is missing");
        }
        return ModelFileSource.localFile(stored);
    }

    private void deleteImportedModel(String path) {
        if (path == null || isContentUri(path)) return;
        File file = new File(path);
        if (new File(deps.activity.getFilesDir(), "models").equals(file.getParentFile())) file.delete();
    }
}
