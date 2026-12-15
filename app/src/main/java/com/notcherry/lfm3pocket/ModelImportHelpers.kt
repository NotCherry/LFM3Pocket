@file:Suppress(
    "TooGenericExceptionCaught",
    "ReturnCount",
    "SwallowedException",
)

package com.notcherry.lfm3pocket

import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.HashSet

/** Shared library/external-store helpers for [ModelImportCoordinator] and [ModelImportFiles]. */
internal fun modelLibraryStore(deps: ModelImportCoordinator.Deps): ModelLibraryStore =
    ModelLibraryStore(deps.preferences.get())

internal fun externalModelStore(deps: ModelImportCoordinator.Deps): ExternalModelStore =
    (deps.activity.application as Lfm3PocketApplication).externalModels()

internal fun resolveTargetModel(
    deps: ModelImportCoordinator.Deps,
    snap: ModelLibraryStore.Snapshot,
    explicitModelId: String?,
): ModelLibraryStore.SavedModel? {
    if (!explicitModelId.isNullOrEmpty()) {
        val m = snap.findModelById(explicitModelId)
        if (m != null) return m
    }
    val loadedKey = deps.runtime.loadedModelKey()
    if (!loadedKey.isNullOrEmpty()) {
        val loaded = snap.findModelByPathOrUri(loadedKey)
        if (loaded != null) return loaded
    }
    return snap.defaultModel()
}

internal fun findAutoMatchForSummary(
    snap: ModelLibraryStore.Snapshot,
    modelSummary: GgufSelection.MetadataSummary?,
): ModelLibraryStore.SavedProjector? {
    if (modelSummary == null || modelSummary.familyId.isEmpty()) return null
    val sorted = ArrayList(snap.projectors)
    sorted.sortWith { a, b -> b.addedAt.compareTo(a.addedAt) }
    for (p in sorted) {
        if (GgufSelection.isCompatible(
                modelSummary.familyId,
                modelSummary.embeddingDim,
                p.familyId,
                p.embeddingDim,
            )
        ) {
            return p
        }
    }
    return null
}

internal fun safeInspectSummary(file: File?): GgufSelection.MetadataSummary? =
    try {
        if (file != null && file.isFile) GgufSelection.inspectSummary(file) else null
    } catch (ignored: Exception) {
        null
    }

internal fun releaseStaleExternalLeases(
    deps: ModelImportCoordinator.Deps,
    store: ExternalModelStore,
) {
    val active = HashSet<String>()
    val loadedModel = deps.runtime.loadedModelKey()
    val loadedProjector = deps.runtime.loadedProjectorKey()
    if (ModelImportCoordinator.isContentUri(loadedModel)) active.add(loadedModel)
    if (ModelImportCoordinator.isContentUri(loadedProjector)) active.add(loadedProjector)
    store.releaseExcept(active)
}

@Throws(IOException::class)
internal fun resolveLoadSource(
    stored: String?,
    store: ExternalModelStore,
    library: ModelLibraryStore?,
    isProjector: Boolean,
): ModelFileSource {
    if (ModelImportCoordinator.isContentUri(stored)) {
        val source = ModelFileSource.external(store.open(Uri.parse(stored)))
        library?.backfillMetadataIfMissing(
            stored,
            isProjector,
            source.sizeBytes(),
            source.safeInspectSummary(),
        )
        return source
    }
    if (stored.isNullOrEmpty() || !File(stored).isFile) {
        throw IOException("Selected model is missing")
    }
    return ModelFileSource.localFile(stored)
}

internal fun deleteImportedModel(deps: ModelImportCoordinator.Deps, path: String?) {
    if (path == null || ModelImportCoordinator.isContentUri(path)) return
    val file = File(path)
    if (File(deps.activity.filesDir, "models") == file.parentFile) file.delete()
}

internal fun pinnedDefaultStatusOrNull(
    deps: ModelImportCoordinator.Deps,
    snap: ModelLibraryStore.Snapshot,
    loadedName: String,
): String? {
    if (snap.startupDefaultMode != ModelLibraryStore.StartupDefaultMode.PINNED) return null
    val def = snap.defaultModel() ?: return null
    if (def.displayName == loadedName) return null
    return deps.activity.getString(
        R.string.loaded_with_pinned_default_status,
        loadedName,
        def.displayName,
    )
}

internal fun notifyDefaultContextIfPinned(
    deps: ModelImportCoordinator.Deps,
    snap: ModelLibraryStore.Snapshot,
    loadedName: String,
) {
    val msg = pinnedDefaultStatusOrNull(deps, snap, loadedName) ?: return
    deps.activity.runOnUiThread {
        if (!deps.isDestroyed.asBoolean) deps.setChatStatus.accept(msg)
    }
}
