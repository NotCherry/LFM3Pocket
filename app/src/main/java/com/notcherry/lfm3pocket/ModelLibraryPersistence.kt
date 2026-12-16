package com.notcherry.lfm3pocket

import android.content.SharedPreferences
import com.notcherry.lfm3pocket.ModelLibraryStore.Companion.KEY_CORRUPT_BACKUP
import com.notcherry.lfm3pocket.ModelLibraryStore.Companion.KEY_LIBRARY_JSON
import com.notcherry.lfm3pocket.ModelLibraryStore.Companion.KEY_STARTUP_DEFAULT_MODE
import com.notcherry.lfm3pocket.ModelLibraryStore.Modality
import com.notcherry.lfm3pocket.ModelLibraryStore.ProjectorPreference
import com.notcherry.lfm3pocket.ModelLibraryStore.SavedModel
import com.notcherry.lfm3pocket.ModelLibraryStore.SavedProjector
import com.notcherry.lfm3pocket.ModelLibraryStore.Snapshot
import com.notcherry.lfm3pocket.ModelLibraryStore.Source
import com.notcherry.lfm3pocket.ModelLibraryStore.StartupDefaultMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persistence and legacy-migration internals of [ModelLibraryStore], extracted verbatim
 * (batch 50 file split). Shares the store's lock and snapshot cache via constructor
 * callbacks so locking and caching semantics are unchanged.
 */
internal class ModelLibraryPersistence(
    private val prefs: SharedPreferences,
    private val lock: Any,
    private val snapshot: () -> Snapshot,
    private val onCacheUpdated: (ModelLibraryCacheEntry) -> Unit,
) {

    /**
     * One-time migration of legacy `MainActivity` single-slot prefs and any previously
     * remembered `ExternalModelStore` entries. Performs GGUF header inspection for file paths,
     * so callers should invoke this from a background worker rather than per-frame UI updates.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ComplexCondition", "MaxLineLength")
    fun reconcile(externalStore: ExternalModelStore?): Snapshot {
        synchronized(lock) {
            val state = readMutableState(backupOnCorrupt = true)
            if (state.parseCorrupted) {
                // Never overwrite a corrupt library JSON or wipe legacy prefs automatically.
                return snapshot()
            }

            var changed = false
            val legacyModel = prefs.getString("model", "").orEmpty()
            val legacyModelName = prefs.getString("model_name", "").orEmpty()
            val legacyMmproj = prefs.getString("mmproj", "").orEmpty()
            val legacyProjName = prefs.getString("projector_name", "").orEmpty()

            // Migrate legacy single-slot model ONLY once (when !migratedLegacy) OR if an external
            // harness seeded an unknown `model` path directly into SharedPreferences.
            if (legacyModel.isNotEmpty()) {
                val existing = state.findModelByPathOrUri(legacyModel)
                if (existing == null) {
                    val src = if (isContentUri(legacyModel)) Source.EXTERNAL_URI else Source.IMPORTED
                    val size = if (src == Source.IMPORTED) safeFileLength(legacyModel) else -1L
                    val meta = if (src == Source.IMPORTED) safeInspectLibrarySummary(File(legacyModel)) else null
                    var pairedPref = ProjectorPreference.AUTO
                    var pairedProjId = ""

                    if (legacyMmproj.isNotEmpty()) {
                        var proj = state.findProjectorByPathOrUri(legacyMmproj)
                        if (proj == null) {
                            val pSrc = if (isContentUri(legacyMmproj)) Source.EXTERNAL_URI else Source.IMPORTED
                            val pSize = if (pSrc == Source.IMPORTED) safeFileLength(legacyMmproj) else -1L
                            val pMeta = if (pSrc == Source.IMPORTED) safeInspectLibrarySummary(File(legacyMmproj)) else null
                            var mod = if (pMeta == null) Modality.VISION else Modality.fromFlags(pMeta.hasVision, pMeta.hasAudio)
                            if (mod == Modality.TEXT) mod = Modality.VISION
                            proj = SavedProjector(
                                id = UUID.randomUUID().toString(),
                                source = pSrc,
                                pathOrUri = legacyMmproj,
                                displayName = legacyProjName.ifBlank { fallbackName(legacyMmproj, "Projector") },
                                sizeBytes = pSize,
                                familyId = pMeta?.familyId.orEmpty(),
                                familyLabel = pMeta?.familyLabel.orEmpty(),
                                embeddingDim = pMeta?.embeddingDim ?: 0L,
                                modality = mod,
                                addedAt = System.currentTimeMillis(),
                            )
                            state.projectors.add(0, proj)
                        }
                        pairedPref = ProjectorPreference.EXPLICIT
                        pairedProjId = proj.id
                    }

                    val created = SavedModel(
                        id = UUID.randomUUID().toString(),
                        source = src,
                        pathOrUri = legacyModel,
                        displayName = legacyModelName.ifBlank { fallbackName(legacyModel, "GGUF") },
                        sizeBytes = size,
                        familyId = meta?.familyId.orEmpty(),
                        familyLabel = meta?.familyLabel.orEmpty(),
                        embeddingDim = meta?.embeddingDim ?: 0L,
                        projectorPreference = pairedPref,
                        projectorId = pairedProjId,
                        lastUsedAt = System.currentTimeMillis(),
                    )
                    state.models.add(0, created)
                    if (state.defaultModelId.isEmpty() || !state.migratedLegacy) {
                        state.defaultModelId = created.id
                    }
                    changed = true
                } else if (!state.migratedLegacy && legacyMmproj.isNotEmpty() &&
                    existing.projectorPreference == ProjectorPreference.AUTO &&
                    existing.projectorId.isEmpty()
                ) {
                    var proj = state.findProjectorByPathOrUri(legacyMmproj)
                    if (proj == null) {
                        val pSrc = if (isContentUri(legacyMmproj)) Source.EXTERNAL_URI else Source.IMPORTED
                        val pSize = if (pSrc == Source.IMPORTED) safeFileLength(legacyMmproj) else -1L
                        val pMeta = if (pSrc == Source.IMPORTED) safeInspectLibrarySummary(File(legacyMmproj)) else null
                        var mod = if (pMeta == null) Modality.VISION else Modality.fromFlags(pMeta.hasVision, pMeta.hasAudio)
                        if (mod == Modality.TEXT) mod = Modality.VISION
                        proj = SavedProjector(
                            id = UUID.randomUUID().toString(),
                            source = pSrc,
                            pathOrUri = legacyMmproj,
                            displayName = legacyProjName.ifBlank { fallbackName(legacyMmproj, "Projector") },
                            sizeBytes = pSize,
                            familyId = pMeta?.familyId.orEmpty(),
                            familyLabel = pMeta?.familyLabel.orEmpty(),
                            embeddingDim = pMeta?.embeddingDim ?: 0L,
                            modality = mod,
                            addedAt = System.currentTimeMillis(),
                        )
                        state.projectors.add(0, proj)
                    }
                    state.replaceModel(existing.withPairing(ProjectorPreference.EXPLICIT, proj.id))
                    changed = true
                }
            }

            if (externalStore != null && !state.migratedLegacy) {
                for (entry in externalStore.list()) {
                    val uri = entry.uri
                    if (uri.isNullOrEmpty()) continue
                    if (entry.projector) {
                        if (state.findProjectorByPathOrUri(uri) == null) {
                            state.projectors.add(
                                SavedProjector(
                                    id = UUID.randomUUID().toString(),
                                    source = Source.EXTERNAL_URI,
                                    pathOrUri = uri,
                                    displayName = entry.displayName.ifBlank { "Projector" },
                                    sizeBytes = -1L,
                                    familyId = "",
                                    familyLabel = "",
                                    embeddingDim = 0L,
                                    modality = Modality.VISION,
                                    addedAt = System.currentTimeMillis(),
                                ),
                            )
                            changed = true
                        }
                    } else if (state.findModelByPathOrUri(uri) == null) {
                        val m = SavedModel(
                            id = UUID.randomUUID().toString(),
                            source = Source.EXTERNAL_URI,
                            pathOrUri = uri,
                            displayName = entry.displayName.ifBlank { "GGUF" },
                            sizeBytes = -1L,
                            familyId = "",
                            familyLabel = "",
                            embeddingDim = 0L,
                            projectorPreference = ProjectorPreference.AUTO,
                            projectorId = "",
                            lastUsedAt = System.currentTimeMillis(),
                        )
                        state.models.add(m)
                        if (state.defaultModelId.isEmpty()) state.defaultModelId = m.id
                        changed = true
                    }
                }
            }

            if (state.defaultModelId.isNotEmpty() && state.findModelById(state.defaultModelId) == null) {
                state.defaultModelId = state.models.firstOrNull()?.id.orEmpty()
                changed = true
            }
            if (state.defaultModelId.isEmpty() && state.models.isNotEmpty()) {
                state.defaultModelId = state.models[0].id
                changed = true
            }
            if (!state.migratedLegacy && (state.models.isNotEmpty() || state.projectors.isNotEmpty())) {
                state.migratedLegacy = true
                changed = true
            }

            if (changed) {
                persistAndSync(state)
            }
            return state.toSnapshot()
        }
    }

    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
        "LoopWithTooManyJumpStatements",
    )
    fun readMutableState(backupOnCorrupt: Boolean): ModelLibraryMutableState {
        val state = ModelLibraryMutableState()
        state.startupDefaultMode = StartupDefaultMode.fromWire(
            prefs.getString(KEY_STARTUP_DEFAULT_MODE, "PINNED"),
        )
        val json = prefs.getString(KEY_LIBRARY_JSON, "").orEmpty()
        if (json.isBlank()) return state
        try {
            val root = JSONObject(json)
            state.defaultModelId = root.optString("defaultModelId", "")
            state.migratedLegacy = root.optBoolean("migratedLegacy", true)
            if (root.has("startupDefaultMode")) {
                state.startupDefaultMode = StartupDefaultMode.fromWire(
                    root.optString("startupDefaultMode", state.startupDefaultMode.name),
                )
            }
            val models = root.optJSONArray("models")
            if (models != null) {
                for (i in 0 until models.length()) {
                    val item = models.optJSONObject(i) ?: continue
                    val pathOrUri = item.optString("pathOrUri", "")
                    if (pathOrUri.isEmpty()) continue
                    state.models.add(
                        SavedModel(
                            id = item.optString("id", "").ifEmpty { UUID.randomUUID().toString() },
                            source = Source.fromWire(item.optString("source", "IMPORTED")),
                            pathOrUri = pathOrUri,
                            displayName = item.optString("displayName", "").ifBlank {
                                fallbackName(pathOrUri, "GGUF")
                            },
                            sizeBytes = maxOf(-1L, item.optLong("sizeBytes", -1L)),
                            familyId = item.optString("familyId", ""),
                            familyLabel = item.optString("familyLabel", ""),
                            embeddingDim = maxOf(0L, item.optLong("embeddingDim", 0L)),
                            projectorPreference = ProjectorPreference.fromWire(
                                item.optString("projectorPreference", "AUTO"),
                            ),
                            projectorId = item.optString("projectorId", ""),
                            lastUsedAt = maxOf(0L, item.optLong("lastUsedAt", 0L)),
                        ),
                    )
                }
            }
            val projectors = root.optJSONArray("projectors")
            if (projectors != null) {
                for (i in 0 until projectors.length()) {
                    val item = projectors.optJSONObject(i) ?: continue
                    val pathOrUri = item.optString("pathOrUri", "")
                    if (pathOrUri.isEmpty()) continue
                    var mod = Modality.fromWire(item.optString("modality", "VISION"))
                    if (mod == Modality.TEXT) mod = Modality.VISION
                    state.projectors.add(
                        SavedProjector(
                            id = item.optString("id", "").ifEmpty { UUID.randomUUID().toString() },
                            source = Source.fromWire(item.optString("source", "IMPORTED")),
                            pathOrUri = pathOrUri,
                            displayName = item.optString("displayName", "").ifBlank {
                                fallbackName(pathOrUri, "Projector")
                            },
                            sizeBytes = maxOf(-1L, item.optLong("sizeBytes", -1L)),
                            familyId = item.optString("familyId", ""),
                            familyLabel = item.optString("familyLabel", ""),
                            embeddingDim = maxOf(0L, item.optLong("embeddingDim", 0L)),
                            modality = mod,
                            addedAt = maxOf(0L, item.optLong("addedAt", 0L)),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            if (backupOnCorrupt) {
                prefs.edit().putString(KEY_CORRUPT_BACKUP, json).apply()
            }
            return ModelLibraryMutableState(parseCorrupted = true, startupDefaultMode = state.startupDefaultMode)
        }
        state.models.sortByDescending { it.lastUsedAt }
        return state
    }

    @Suppress("LongMethod")
    fun persistAndSync(state: ModelLibraryMutableState) {
        val root = JSONObject()
        try {
            root.put("version", 1)
            root.put("migratedLegacy", state.migratedLegacy)
            root.put("defaultModelId", state.defaultModelId)
            root.put("startupDefaultMode", state.startupDefaultMode.name)
            val modelsArray = JSONArray()
            for (m in state.models) {
                val obj = JSONObject()
                obj.put("id", m.id)
                obj.put("source", m.source.name)
                obj.put("pathOrUri", m.pathOrUri)
                obj.put("displayName", m.displayName)
                obj.put("sizeBytes", m.sizeBytes)
                obj.put("familyId", m.familyId)
                obj.put("familyLabel", m.familyLabel)
                obj.put("embeddingDim", m.embeddingDim)
                obj.put("projectorPreference", m.projectorPreference.name)
                obj.put("projectorId", m.projectorId)
                obj.put("lastUsedAt", m.lastUsedAt)
                modelsArray.put(obj)
            }
            root.put("models", modelsArray)

            val projectorsArray = JSONArray()
            for (p in state.projectors) {
                val obj = JSONObject()
                obj.put("id", p.id)
                obj.put("source", p.source.name)
                obj.put("pathOrUri", p.pathOrUri)
                obj.put("displayName", p.displayName)
                obj.put("sizeBytes", p.sizeBytes)
                obj.put("familyId", p.familyId)
                obj.put("familyLabel", p.familyLabel)
                obj.put("embeddingDim", p.embeddingDim)
                obj.put("modality", p.modality.name)
                obj.put("addedAt", p.addedAt)
                projectorsArray.put(obj)
            }
            root.put("projectors", projectorsArray)
        } catch (_: Exception) { }

        val snap = state.toSnapshot()
        val defaultModel = snap.defaultModel()
        val defaultProj = defaultModel?.let { snap.resolveEffectiveProjector(it) }
        val jsonOut = root.toString()

        val editor = prefs.edit()
            .putString(KEY_LIBRARY_JSON, jsonOut)
            .putString(KEY_STARTUP_DEFAULT_MODE, state.startupDefaultMode.name)
        if (defaultModel == null) {
            editor.remove("model").remove("model_name").remove("mmproj").remove("projector_name")
        } else {
            editor.putString("model", defaultModel.pathOrUri)
                .putString("model_name", defaultModel.displayName)
            if (defaultProj == null) {
                editor.remove("mmproj").remove("projector_name")
            } else {
                editor.putString("mmproj", defaultProj.pathOrUri)
                    .putString("projector_name", defaultProj.displayName)
            }
        }
        editor.apply()

        val legacyModel = defaultModel?.pathOrUri.orEmpty()
        val legacyProj = defaultProj?.pathOrUri.orEmpty()
        onCacheUpdated(ModelLibraryCacheEntry(
            prefs = prefs,
            rawJson = jsonOut,
            modeWire = state.startupDefaultMode.name,
            legacyModel = legacyModel,
            legacyMmproj = legacyProj,
            snapshot = snap,
            ),
        )
    }
}

internal class ModelLibraryMutableState(
    val parseCorrupted: Boolean = false,
    var startupDefaultMode: StartupDefaultMode = StartupDefaultMode.PINNED,
) {
    val models = ArrayList<SavedModel>()
    val projectors = ArrayList<SavedProjector>()
    var defaultModelId: String = ""
    var migratedLegacy: Boolean = false

    fun findModelById(id: String): SavedModel? = models.firstOrNull { it.id == id }
    fun findModelByPathOrUri(pathOrUri: String): SavedModel? = models.firstOrNull { it.pathOrUri == pathOrUri }
    fun findProjectorByPathOrUri(pathOrUri: String): SavedProjector? =
        projectors.firstOrNull { it.pathOrUri == pathOrUri }

    fun replaceModel(updated: SavedModel) {
        val idx = models.indexOfFirst { it.id == updated.id }
        if (idx >= 0) models[idx] = updated else models.add(0, updated)
    }

    fun replaceProjector(updated: SavedProjector) {
        val idx = projectors.indexOfFirst { it.id == updated.id }
        if (idx >= 0) projectors[idx] = updated else projectors.add(0, updated)
    }

    fun toSnapshot(): Snapshot = Snapshot(models, projectors, defaultModelId, startupDefaultMode)
}

internal class ModelLibraryCacheEntry(
    val prefs: SharedPreferences,
    val rawJson: String,
    val modeWire: String,
    val legacyModel: String,
    val legacyMmproj: String,
    val snapshot: Snapshot,
)

internal fun isContentUri(value: String?): Boolean =
    value != null && value.startsWith("content:")

internal fun fallbackName(pathOrUri: String?, def: String): String {
    if (pathOrUri.isNullOrEmpty() || isContentUri(pathOrUri)) return def
    val name = File(pathOrUri).name
    return name.ifEmpty { def }
}

internal fun safeFileLength(path: String): Long = try {
    val f = File(path)
    if (f.isFile) f.length() else -1L
} catch (_: Exception) {
    -1L
}

internal fun safeInspectLibrarySummary(file: File): GgufSelection.MetadataSummary? = try {
    if (file.isFile) GgufSelection.inspectSummary(file) else null
} catch (_: Exception) {
    null
}
