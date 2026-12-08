package com.notcherry.lfm3pocket

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.UUID

/**
 * Unified persistent library of saved GGUF models, reusable multimodal projectors,
 * per-model projector pairings, and startup default configuration.
 *
 * Stored inside `MainActivity` preferences (`model_library_json` and `startup_default_mode`)
 * and synchronized outward to legacy `model` / `mmproj` keys for the active startup default
 * so cold preloading and existing callers remain compatible.
 */
class ModelLibraryStore(private val prefs: SharedPreferences) {

    enum class StartupDefaultMode {
        PINNED,
        LAST_LOADED;

        companion object {
            @JvmStatic
            fun fromWire(raw: String?): StartupDefaultMode =
                if ("LAST_LOADED".equals(raw, ignoreCase = true)) LAST_LOADED else PINNED
        }
    }

    enum class Source {
        IMPORTED,
        EXTERNAL_URI;

        companion object {
            @JvmStatic
            fun fromWire(raw: String?): Source =
                if ("EXTERNAL_URI".equals(raw, ignoreCase = true)) EXTERNAL_URI else IMPORTED
        }
    }

    enum class ProjectorPreference {
        AUTO,
        EXPLICIT,
        TEXT_ONLY;

        companion object {
            @JvmStatic
            fun fromWire(raw: String?): ProjectorPreference = when {
                "EXPLICIT".equals(raw, ignoreCase = true) -> EXPLICIT
                "TEXT_ONLY".equals(raw, ignoreCase = true) -> TEXT_ONLY
                else -> AUTO
            }
        }
    }

    enum class Modality {
        TEXT,
        VISION,
        AUDIO,
        OMNI;

        companion object {
            @JvmStatic
            fun fromWire(raw: String?): Modality = when {
                "VISION".equals(raw, ignoreCase = true) -> VISION
                "AUDIO".equals(raw, ignoreCase = true) -> AUDIO
                "OMNI".equals(raw, ignoreCase = true) -> OMNI
                else -> TEXT
            }

            @JvmStatic
            fun fromFlags(vision: Boolean, audio: Boolean): Modality = when {
                vision && audio -> OMNI
                vision -> VISION
                audio -> AUDIO
                else -> TEXT
            }
        }
    }

    data class SavedModel(
        @JvmField val id: String,
        @JvmField val source: Source,
        @JvmField val pathOrUri: String,
        @JvmField val displayName: String,
        @JvmField val sizeBytes: Long,
        @JvmField val familyId: String,
        @JvmField val familyLabel: String,
        @JvmField val embeddingDim: Long,
        @JvmField val projectorPreference: ProjectorPreference,
        @JvmField val projectorId: String,
        @JvmField val lastUsedAt: Long,
    ) {
        fun withPairing(pref: ProjectorPreference, projId: String?): SavedModel =
            copy(projectorPreference = pref, projectorId = projId.orEmpty())

        fun withMetadata(
            name: String?,
            size: Long,
            famId: String?,
            famLabel: String?,
            dim: Long,
            usedAt: Long,
        ): SavedModel = copy(
            displayName = name?.trim()?.takeIf { it.isNotEmpty() } ?: displayName,
            sizeBytes = if (size >= 0L) size else sizeBytes,
            familyId = famId?.takeIf { it.isNotEmpty() } ?: familyId,
            familyLabel = famLabel?.takeIf { it.isNotEmpty() } ?: familyLabel,
            embeddingDim = if (dim > 0L) dim else embeddingDim,
            lastUsedAt = maxOf(lastUsedAt, usedAt),
        )

        fun withLastUsedAt(usedAt: Long): SavedModel = copy(lastUsedAt = usedAt)
    }

    data class SavedProjector(
        @JvmField val id: String,
        @JvmField val source: Source,
        @JvmField val pathOrUri: String,
        @JvmField val displayName: String,
        @JvmField val sizeBytes: Long,
        @JvmField val familyId: String,
        @JvmField val familyLabel: String,
        @JvmField val embeddingDim: Long,
        @JvmField val modality: Modality,
        @JvmField val addedAt: Long,
    ) {
        fun withMetadata(
            name: String?,
            size: Long,
            famId: String?,
            famLabel: String?,
            dim: Long,
            mod: Modality?,
            timestamp: Long,
        ): SavedProjector = copy(
            displayName = name?.trim()?.takeIf { it.isNotEmpty() } ?: displayName,
            sizeBytes = if (size >= 0L) size else sizeBytes,
            familyId = famId?.takeIf { it.isNotEmpty() } ?: familyId,
            familyLabel = famLabel?.takeIf { it.isNotEmpty() } ?: familyLabel,
            embeddingDim = if (dim > 0L) dim else embeddingDim,
            modality = mod?.takeIf { it != Modality.TEXT } ?: modality,
            addedAt = maxOf(addedAt, timestamp),
        )
    }

    class Snapshot(
        models: List<SavedModel>,
        projectors: List<SavedProjector>,
        defaultModelId: String?,
        startupDefaultMode: StartupDefaultMode?,
    ) {
        @JvmField
        val models: List<SavedModel> = Collections.unmodifiableList(ArrayList(models))

        @JvmField
        val projectors: List<SavedProjector> = Collections.unmodifiableList(ArrayList(projectors))

        @JvmField
        val defaultModelId: String = defaultModelId.orEmpty()

        @JvmField
        val startupDefaultMode: StartupDefaultMode = startupDefaultMode ?: StartupDefaultMode.PINNED

        fun defaultModel(): SavedModel? = models.firstOrNull { it.id == defaultModelId }

        fun findModelById(id: String?): SavedModel? =
            if (id.isNullOrEmpty()) null else models.firstOrNull { it.id == id }

        fun findModelByPathOrUri(pathOrUri: String?): SavedModel? =
            if (pathOrUri.isNullOrEmpty()) null else models.firstOrNull { it.pathOrUri == pathOrUri }

        fun findProjectorById(id: String?): SavedProjector? =
            if (id.isNullOrEmpty()) null else projectors.firstOrNull { it.id == id }

        fun findProjectorByPathOrUri(pathOrUri: String?): SavedProjector? =
            if (pathOrUri.isNullOrEmpty()) null else projectors.firstOrNull { it.pathOrUri == pathOrUri }

        fun resolveEffectiveProjector(model: SavedModel?): SavedProjector? {
            if (model == null) return null
            return when (model.projectorPreference) {
                ProjectorPreference.TEXT_ONLY -> null
                ProjectorPreference.EXPLICIT -> findProjectorById(model.projectorId)
                ProjectorPreference.AUTO -> compatibleProjectorsFor(model).firstOrNull()
            }
        }

        fun isAutoMatchedProjector(model: SavedModel?): Boolean =
            model != null && model.projectorPreference == ProjectorPreference.AUTO &&
                resolveEffectiveProjector(model) != null

        fun compatibleProjectorsFor(model: SavedModel?): List<SavedProjector> {
            if (model == null) return emptyList()
            return projectors
                .filter { GgufSelection.isCompatible(model.familyId, model.embeddingDim, it.familyId, it.embeddingDim) }
                .sortedByDescending { it.addedAt }
        }

        fun incompatibleProjectorsFor(model: SavedModel?): List<SavedProjector> {
            if (model == null) return projectors
            return projectors
                .filterNot { GgufSelection.isCompatible(model.familyId, model.embeddingDim, it.familyId, it.embeddingDim) }
                .sortedByDescending { it.addedAt }
        }

        fun effectiveModalityFor(model: SavedModel?): Modality =
            resolveEffectiveProjector(model)?.modality ?: Modality.TEXT

        fun totalImportedBytes(): Long {
            var total = 0L
            for (m in models) {
                if (m.source == Source.IMPORTED && m.sizeBytes > 0L) total += m.sizeBytes
            }
            for (p in projectors) {
                if (p.source == Source.IMPORTED && p.sizeBytes > 0L) total += p.sizeBytes
            }
            return total
        }

        fun allExternalUris(): Set<String> {
            val uris = LinkedHashSet<String>()
            for (m in models) {
                if (m.source == Source.EXTERNAL_URI && m.pathOrUri.isNotEmpty()) uris.add(m.pathOrUri)
            }
            for (p in projectors) {
                if (p.source == Source.EXTERNAL_URI && p.pathOrUri.isNotEmpty()) uris.add(p.pathOrUri)
            }
            return Collections.unmodifiableSet(uris)
        }
    }

    /**
     * Pure in-memory read of the library state (safe on the UI thread; zero File or GGUF I/O).
     * Returns an unpersisted fallback view from legacy `model` prefs if JSON is absent/corrupt.
     */
    fun snapshot(): Snapshot {
        synchronized(LOCK) {
            val rawJson = prefs.getString(KEY_LIBRARY_JSON, "").orEmpty()
            val modeWire = prefs.getString(KEY_STARTUP_DEFAULT_MODE, "PINNED").orEmpty()
            val legacyModel = prefs.getString("model", "").orEmpty()
            val legacyModelName = prefs.getString("model_name", "").orEmpty()
            val legacyMmproj = prefs.getString("mmproj", "").orEmpty()
            val legacyProjName = prefs.getString("projector_name", "").orEmpty()

            val cached = cachedEntry
            if (cached != null &&
                cached.prefs === prefs &&
                cached.rawJson == rawJson &&
                cached.modeWire == modeWire &&
                cached.legacyModel == legacyModel &&
                cached.legacyMmproj == legacyMmproj
            ) {
                return cached.snapshot
            }

            val state = readMutableState(backupOnCorrupt = false)
            val snap = if (state.models.isEmpty() && legacyModel.isNotEmpty()) {
                // Non-mutating UI fallback before worker reconcile finishes (or if JSON was corrupt).
                val fallbackModels = ArrayList<SavedModel>()
                val fallbackProjs = ArrayList<SavedProjector>()
                var pairedProjId = ""
                var pref = ProjectorPreference.AUTO
                if (legacyMmproj.isNotEmpty()) {
                    val p = SavedProjector(
                        id = "legacy-proj",
                        source = if (isContentUri(legacyMmproj)) Source.EXTERNAL_URI else Source.IMPORTED,
                        pathOrUri = legacyMmproj,
                        displayName = legacyProjName.ifBlank { fallbackName(legacyMmproj, "Projector") },
                        sizeBytes = -1L,
                        familyId = "",
                        familyLabel = "",
                        embeddingDim = 0L,
                        modality = Modality.VISION,
                        addedAt = 0L,
                    )
                    fallbackProjs.add(p)
                    pairedProjId = p.id
                    pref = ProjectorPreference.EXPLICIT
                }
                val m = SavedModel(
                    id = "legacy-model",
                    source = if (isContentUri(legacyModel)) Source.EXTERNAL_URI else Source.IMPORTED,
                    pathOrUri = legacyModel,
                    displayName = legacyModelName.ifBlank { fallbackName(legacyModel, "GGUF") },
                    sizeBytes = -1L,
                    familyId = "",
                    familyLabel = "",
                    embeddingDim = 0L,
                    projectorPreference = pref,
                    projectorId = pairedProjId,
                    lastUsedAt = 0L,
                )
                fallbackModels.add(m)
                Snapshot(fallbackModels, fallbackProjs, m.id, state.startupDefaultMode)
            } else {
                state.toSnapshot()
            }

            cachedEntry = CacheEntry(prefs, rawJson, modeWire, legacyModel, legacyMmproj, snap)
            return snap
        }
    }

    /**
     * One-time migration of legacy `MainActivity` single-slot prefs and any previously
     * remembered `ExternalModelStore` entries. Performs GGUF header inspection for file paths,
     * so callers should invoke this from a background worker rather than per-frame UI updates.
     */
    fun reconcile(externalStore: ExternalModelStore?): Snapshot {
        synchronized(LOCK) {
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
                    val meta = if (src == Source.IMPORTED) safeInspectSummary(File(legacyModel)) else null
                    var pairedPref = ProjectorPreference.AUTO
                    var pairedProjId = ""

                    if (legacyMmproj.isNotEmpty()) {
                        var proj = state.findProjectorByPathOrUri(legacyMmproj)
                        if (proj == null) {
                            val pSrc = if (isContentUri(legacyMmproj)) Source.EXTERNAL_URI else Source.IMPORTED
                            val pSize = if (pSrc == Source.IMPORTED) safeFileLength(legacyMmproj) else -1L
                            val pMeta = if (pSrc == Source.IMPORTED) safeInspectSummary(File(legacyMmproj)) else null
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
                        val pMeta = if (pSrc == Source.IMPORTED) safeInspectSummary(File(legacyMmproj)) else null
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

    fun upsertModel(
        source: Source,
        pathOrUri: String,
        displayName: String?,
        sizeBytes: Long,
        meta: GgufSelection.MetadataSummary?,
        nowMs: Long,
    ): SavedModel {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            state.migratedLegacy = true
            val famId = meta?.familyId.orEmpty()
            val famLabel = meta?.familyLabel.orEmpty()
            val dim = meta?.embeddingDim ?: 0L
            val existing = state.findModelByPathOrUri(pathOrUri)
            val saved = if (existing != null) {
                existing.withMetadata(displayName, sizeBytes, famId, famLabel, dim, nowMs).also {
                    state.replaceModel(it)
                }
            } else {
                SavedModel(
                    id = UUID.randomUUID().toString(),
                    source = source,
                    pathOrUri = pathOrUri,
                    displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: fallbackName(pathOrUri, "GGUF"),
                    sizeBytes = maxOf(-1L, sizeBytes),
                    familyId = famId,
                    familyLabel = famLabel,
                    embeddingDim = maxOf(0L, dim),
                    projectorPreference = ProjectorPreference.AUTO,
                    projectorId = "",
                    lastUsedAt = maxOf(0L, nowMs),
                ).also { state.models.add(0, it) }
            }
            if (state.defaultModelId.isEmpty() || state.startupDefaultMode == StartupDefaultMode.LAST_LOADED) {
                state.defaultModelId = saved.id
            }
            persistAndSync(state)
            return saved
        }
    }

    fun upsertProjector(
        source: Source,
        pathOrUri: String,
        displayName: String?,
        sizeBytes: Long,
        meta: GgufSelection.MetadataSummary?,
        nowMs: Long,
    ): SavedProjector {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            state.migratedLegacy = true
            val famId = meta?.familyId.orEmpty()
            val famLabel = meta?.familyLabel.orEmpty()
            val dim = meta?.embeddingDim ?: 0L
            var mod = if (meta == null) Modality.VISION else Modality.fromFlags(meta.hasVision, meta.hasAudio)
            if (mod == Modality.TEXT) mod = Modality.VISION
            val existing = state.findProjectorByPathOrUri(pathOrUri)
            val saved = if (existing != null) {
                existing.withMetadata(displayName, sizeBytes, famId, famLabel, dim, mod, nowMs).also {
                    state.replaceProjector(it)
                }
            } else {
                SavedProjector(
                    id = UUID.randomUUID().toString(),
                    source = source,
                    pathOrUri = pathOrUri,
                    displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: fallbackName(pathOrUri, "Projector"),
                    sizeBytes = maxOf(-1L, sizeBytes),
                    familyId = famId,
                    familyLabel = famLabel,
                    embeddingDim = maxOf(0L, dim),
                    modality = mod,
                    addedAt = maxOf(0L, nowMs),
                ).also { state.projectors.add(0, it) }
            }
            persistAndSync(state)
            return saved
        }
    }

    /** Lazily fills missing GGUF metadata for migrated entries once a readable file/FD is opened. */
    fun backfillMetadataIfMissing(
        pathOrUri: String?,
        isProjector: Boolean,
        sizeBytes: Long,
        meta: GgufSelection.MetadataSummary?,
    ) {
        if (pathOrUri.isNullOrEmpty() || (meta == null && sizeBytes <= 0L)) return
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            if (state.parseCorrupted) return
            if (!isProjector) {
                val m = state.findModelByPathOrUri(pathOrUri) ?: return
                val needsUpdate = (m.familyId.isEmpty() && !(meta?.familyId.isNullOrEmpty())) ||
                    (m.embeddingDim <= 0L && (meta?.embeddingDim ?: 0L) > 0L) ||
                    (m.sizeBytes <= 0L && sizeBytes > 0L)
                if (!needsUpdate) return
                state.replaceModel(
                    m.withMetadata(
                        name = null,
                        size = if (m.sizeBytes <= 0L) sizeBytes else -1L,
                        famId = meta?.familyId,
                        famLabel = meta?.familyLabel,
                        dim = meta?.embeddingDim ?: 0L,
                        usedAt = m.lastUsedAt,
                    ),
                )
                persistAndSync(state)
            } else {
                val p = state.findProjectorByPathOrUri(pathOrUri) ?: return
                val nextMod = if (meta == null) null else Modality.fromFlags(meta.hasVision, meta.hasAudio)
                val needsUpdate = (p.familyId.isEmpty() && !(meta?.familyId.isNullOrEmpty())) ||
                    (p.embeddingDim <= 0L && (meta?.embeddingDim ?: 0L) > 0L) ||
                    (p.sizeBytes <= 0L && sizeBytes > 0L) ||
                    (nextMod != null && nextMod != Modality.TEXT && p.modality != nextMod)
                if (!needsUpdate) return
                state.replaceProjector(
                    p.withMetadata(
                        name = null,
                        size = if (p.sizeBytes <= 0L) sizeBytes else -1L,
                        famId = meta?.familyId,
                        famLabel = meta?.familyLabel,
                        dim = meta?.embeddingDim ?: 0L,
                        mod = nextMod,
                        timestamp = p.addedAt,
                    ),
                )
                persistAndSync(state)
            }
        }
    }

    fun markModelLoaded(modelId: String?, nowMs: Long): Snapshot {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            val model = modelId?.let { state.findModelById(it) }
            if (model != null) {
                state.replaceModel(model.withLastUsedAt(nowMs))
                if (state.defaultModelId.isEmpty() || state.startupDefaultMode == StartupDefaultMode.LAST_LOADED) {
                    state.defaultModelId = model.id
                }
                persistAndSync(state)
            }
            return state.toSnapshot()
        }
    }

    fun setModelProjector(
        modelId: String?,
        pref: ProjectorPreference,
        projectorId: String?,
    ): Snapshot {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            val model = modelId?.let { state.findModelById(it) }
            if (model != null) {
                val resolvedProjId = if (pref == ProjectorPreference.EXPLICIT) projectorId.orEmpty() else ""
                state.replaceModel(model.withPairing(pref, resolvedProjId))
                persistAndSync(state)
            }
            return state.toSnapshot()
        }
    }

    fun setDefaultModel(modelId: String?): Snapshot {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            if (modelId != null && state.findModelById(modelId) != null) {
                state.defaultModelId = modelId
                persistAndSync(state)
            }
            return state.toSnapshot()
        }
    }

    fun setStartupDefaultMode(
        mode: StartupDefaultMode?,
        currentlyLoadedPathOrUri: String?,
    ): Snapshot {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            state.startupDefaultMode = mode ?: StartupDefaultMode.PINNED
            if (state.startupDefaultMode == StartupDefaultMode.LAST_LOADED &&
                !currentlyLoadedPathOrUri.isNullOrEmpty()
            ) {
                val loaded = state.findModelByPathOrUri(currentlyLoadedPathOrUri)
                if (loaded != null) {
                    state.defaultModelId = loaded.id
                }
            }
            persistAndSync(state)
            return state.toSnapshot()
        }
    }

    fun removeModel(modelId: String?): SavedModel? {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            val idx = state.models.indexOfFirst { it.id == modelId }
            if (idx < 0) return null
            val removed = state.models.removeAt(idx)
            if (removed.id == state.defaultModelId) {
                state.defaultModelId = state.models.maxByOrNull { it.lastUsedAt }?.id.orEmpty()
            }
            persistAndSync(state)
            return removed
        }
    }

    fun removeProjector(projectorId: String?): SavedProjector? {
        synchronized(LOCK) {
            val state = readMutableState(backupOnCorrupt = true)
            val idx = state.projectors.indexOfFirst { it.id == projectorId }
            if (idx < 0) return null
            val removed = state.projectors.removeAt(idx)
            for (i in state.models.indices) {
                val m = state.models[i]
                if (m.projectorPreference == ProjectorPreference.EXPLICIT && projectorId == m.projectorId) {
                    // Revert to AUTO rather than TEXT_ONLY since the user did not opt into text-only.
                    state.models[i] = m.withPairing(ProjectorPreference.AUTO, "")
                }
            }
            persistAndSync(state)
            return removed
        }
    }

    private fun readMutableState(backupOnCorrupt: Boolean): MutableState {
        val state = MutableState()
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
            return MutableState(parseCorrupted = true, startupDefaultMode = state.startupDefaultMode)
        }
        state.models.sortByDescending { it.lastUsedAt }
        return state
    }

    private fun persistAndSync(state: MutableState) {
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
        cachedEntry = CacheEntry(
            prefs = prefs,
            rawJson = jsonOut,
            modeWire = state.startupDefaultMode.name,
            legacyModel = legacyModel,
            legacyMmproj = legacyProj,
            snapshot = snap,
        )
    }

    private class MutableState(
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

    private class CacheEntry(
        val prefs: SharedPreferences,
        val rawJson: String,
        val modeWire: String,
        val legacyModel: String,
        val legacyMmproj: String,
        val snapshot: Snapshot,
    )

    companion object {
        const val KEY_LIBRARY_JSON = "model_library_json"
        const val KEY_CORRUPT_BACKUP = "model_library_json_corrupt_backup"
        const val KEY_STARTUP_DEFAULT_MODE = "startup_default_mode"

        private val LOCK = Any()

        @Volatile
        private var cachedEntry: CacheEntry? = null

        @JvmStatic
        fun clearCacheForTests() {
            synchronized(LOCK) { cachedEntry = null }
        }

        @JvmStatic
        fun formatSize(bytes: Long): String {
            if (bytes <= 0L) return ""
            val mb = bytes / (1024.0 * 1024.0)
            if (mb >= 1024.0) return String.format(Locale.US, "%.2f GB", mb / 1024.0)
            if (mb >= 10.0) return String.format(Locale.US, "%.0f MB", mb)
            return String.format(Locale.US, "%.1f MB", maxOf(0.1, mb))
        }

        private fun isContentUri(value: String?): Boolean =
            value != null && value.startsWith("content:")

        private fun fallbackName(pathOrUri: String?, def: String): String {
            if (pathOrUri.isNullOrEmpty() || isContentUri(pathOrUri)) return def
            val name = File(pathOrUri).name
            return name.ifEmpty { def }
        }

        private fun safeFileLength(path: String): Long = try {
            val f = File(path)
            if (f.isFile) f.length() else -1L
        } catch (_: Exception) {
            -1L
        }

        private fun safeInspectSummary(file: File): GgufSelection.MetadataSummary? = try {
            if (file.isFile) GgufSelection.inspectSummary(file) else null
        } catch (_: Exception) {
            null
        }
    }
}
