package com.notcherry.lfm3pocket;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Unified persistent library of saved GGUF models, reusable multimodal projectors,
 * per-model projector pairings, and startup default configuration.
 *
 * <p>Stored inside {@code MainActivity} preferences ({@code model_library_json} and
 * {@code startup_default_mode}) and synchronized back to legacy {@code model} / {@code mmproj}
 * keys for the active startup default so cold preloading and existing callers stay seamless.
 */
public final class ModelLibraryStore {
    public static final String KEY_LIBRARY_JSON = "model_library_json";
    public static final String KEY_STARTUP_DEFAULT_MODE = "startup_default_mode";

    public enum StartupDefaultMode {
        PINNED,
        LAST_LOADED;

        public static StartupDefaultMode fromWire(String raw) {
            if ("LAST_LOADED".equalsIgnoreCase(raw)) return LAST_LOADED;
            return PINNED;
        }
    }

    public enum Source {
        IMPORTED,
        EXTERNAL_URI;

        public static Source fromWire(String raw) {
            if ("EXTERNAL_URI".equalsIgnoreCase(raw)) return EXTERNAL_URI;
            return IMPORTED;
        }
    }

    public enum ProjectorPreference {
        AUTO,
        EXPLICIT,
        TEXT_ONLY;

        public static ProjectorPreference fromWire(String raw) {
            if ("EXPLICIT".equalsIgnoreCase(raw)) return EXPLICIT;
            if ("TEXT_ONLY".equalsIgnoreCase(raw)) return TEXT_ONLY;
            return AUTO;
        }
    }

    public enum Modality {
        TEXT,
        VISION,
        AUDIO,
        OMNI;

        public static Modality fromWire(String raw) {
            if ("VISION".equalsIgnoreCase(raw)) return VISION;
            if ("AUDIO".equalsIgnoreCase(raw)) return AUDIO;
            if ("OMNI".equalsIgnoreCase(raw)) return OMNI;
            return TEXT;
        }

        public static Modality fromFlags(boolean vision, boolean audio) {
            if (vision && audio) return OMNI;
            if (vision) return VISION;
            if (audio) return AUDIO;
            return TEXT;
        }
    }

    public static final class SavedModel {
        public final String id;
        public final Source source;
        public final String pathOrUri;
        public final String displayName;
        public final long sizeBytes;
        public final String familyId;
        public final String familyLabel;
        public final long embeddingDim;
        public final ProjectorPreference projectorPreference;
        public final String projectorId;
        public final long lastUsedAt;

        public SavedModel(String id, Source source, String pathOrUri, String displayName,
                          long sizeBytes, String familyId, String familyLabel, long embeddingDim,
                          ProjectorPreference projectorPreference, String projectorId, long lastUsedAt) {
            this.id = id == null || id.isEmpty() ? UUID.randomUUID().toString() : id;
            this.source = source == null ? Source.IMPORTED : source;
            this.pathOrUri = pathOrUri == null ? "" : pathOrUri;
            this.displayName = displayName == null || displayName.trim().isEmpty()
                    ? fallbackName(this.pathOrUri, "GGUF") : displayName.trim();
            this.sizeBytes = Math.max(-1L, sizeBytes);
            this.familyId = familyId == null ? "" : familyId;
            this.familyLabel = familyLabel == null ? "" : familyLabel;
            this.embeddingDim = Math.max(0L, embeddingDim);
            this.projectorPreference = projectorPreference == null
                    ? ProjectorPreference.AUTO : projectorPreference;
            this.projectorId = projectorId == null ? "" : projectorId;
            this.lastUsedAt = Math.max(0L, lastUsedAt);
        }

        SavedModel withPairing(ProjectorPreference pref, String projId) {
            return new SavedModel(id, source, pathOrUri, displayName, sizeBytes, familyId,
                    familyLabel, embeddingDim, pref, projId == null ? "" : projId, lastUsedAt);
        }

        SavedModel withMetadata(String name, long size, String famId, String famLabel,
                                long dim, long usedAt) {
            return new SavedModel(id, source, pathOrUri,
                    name == null || name.trim().isEmpty() ? displayName : name.trim(),
                    size >= 0L ? size : sizeBytes,
                    famId != null && !famId.isEmpty() ? famId : familyId,
                    famLabel != null && !famLabel.isEmpty() ? famLabel : familyLabel,
                    dim > 0L ? dim : embeddingDim,
                    projectorPreference, projectorId, Math.max(lastUsedAt, usedAt));
        }

        SavedModel withLastUsedAt(long usedAt) {
            return new SavedModel(id, source, pathOrUri, displayName, sizeBytes, familyId,
                    familyLabel, embeddingDim, projectorPreference, projectorId, usedAt);
        }
    }

    public static final class SavedProjector {
        public final String id;
        public final Source source;
        public final String pathOrUri;
        public final String displayName;
        public final long sizeBytes;
        public final String familyId;
        public final String familyLabel;
        public final long embeddingDim;
        public final Modality modality;
        public final long addedAt;

        public SavedProjector(String id, Source source, String pathOrUri, String displayName,
                              long sizeBytes, String familyId, String familyLabel, long embeddingDim,
                              Modality modality, long addedAt) {
            this.id = id == null || id.isEmpty() ? UUID.randomUUID().toString() : id;
            this.source = source == null ? Source.IMPORTED : source;
            this.pathOrUri = pathOrUri == null ? "" : pathOrUri;
            this.displayName = displayName == null || displayName.trim().isEmpty()
                    ? fallbackName(this.pathOrUri, "Projector") : displayName.trim();
            this.sizeBytes = Math.max(-1L, sizeBytes);
            this.familyId = familyId == null ? "" : familyId;
            this.familyLabel = familyLabel == null ? "" : familyLabel;
            this.embeddingDim = Math.max(0L, embeddingDim);
            this.modality = modality == null || modality == Modality.TEXT ? Modality.VISION : modality;
            this.addedAt = Math.max(0L, addedAt);
        }

        SavedProjector withMetadata(String name, long size, String famId, String famLabel,
                                    long dim, Modality mod, long timestamp) {
            return new SavedProjector(id, source, pathOrUri,
                    name == null || name.trim().isEmpty() ? displayName : name.trim(),
                    size >= 0L ? size : sizeBytes,
                    famId != null && !famId.isEmpty() ? famId : familyId,
                    famLabel != null && !famLabel.isEmpty() ? famLabel : familyLabel,
                    dim > 0L ? dim : embeddingDim,
                    mod != null && mod != Modality.TEXT ? mod : modality,
                    Math.max(addedAt, timestamp));
        }
    }

    public static final class Snapshot {
        public final List<SavedModel> models;
        public final List<SavedProjector> projectors;
        public final String defaultModelId;
        public final StartupDefaultMode startupDefaultMode;

        public Snapshot(List<SavedModel> models, List<SavedProjector> projectors,
                        String defaultModelId, StartupDefaultMode startupDefaultMode) {
            this.models = Collections.unmodifiableList(new ArrayList<>(models));
            this.projectors = Collections.unmodifiableList(new ArrayList<>(projectors));
            this.defaultModelId = defaultModelId == null ? "" : defaultModelId;
            this.startupDefaultMode = startupDefaultMode == null
                    ? StartupDefaultMode.PINNED : startupDefaultMode;
        }

        public SavedModel defaultModel() {
            for (SavedModel m : models) {
                if (m.id.equals(defaultModelId)) return m;
            }
            return null;
        }

        public SavedModel findModelById(String id) {
            if (id == null || id.isEmpty()) return null;
            for (SavedModel m : models) if (m.id.equals(id)) return m;
            return null;
        }

        public SavedModel findModelByPathOrUri(String pathOrUri) {
            if (pathOrUri == null || pathOrUri.isEmpty()) return null;
            for (SavedModel m : models) if (m.pathOrUri.equals(pathOrUri)) return m;
            return null;
        }

        public SavedProjector findProjectorById(String id) {
            if (id == null || id.isEmpty()) return null;
            for (SavedProjector p : projectors) if (p.id.equals(id)) return p;
            return null;
        }

        public SavedProjector findProjectorByPathOrUri(String pathOrUri) {
            if (pathOrUri == null || pathOrUri.isEmpty()) return null;
            for (SavedProjector p : projectors) if (p.pathOrUri.equals(pathOrUri)) return p;
            return null;
        }

        public SavedProjector resolveEffectiveProjector(SavedModel model) {
            if (model == null) return null;
            if (model.projectorPreference == ProjectorPreference.TEXT_ONLY) return null;
            if (model.projectorPreference == ProjectorPreference.EXPLICIT) {
                return findProjectorById(model.projectorId);
            }
            List<SavedProjector> compatible = compatibleProjectorsFor(model);
            return compatible.isEmpty() ? null : compatible.get(0);
        }

        public boolean isAutoMatchedProjector(SavedModel model) {
            return model != null
                    && model.projectorPreference == ProjectorPreference.AUTO
                    && resolveEffectiveProjector(model) != null;
        }

        public List<SavedProjector> compatibleProjectorsFor(SavedModel model) {
            if (model == null) return Collections.emptyList();
            ArrayList<SavedProjector> matches = new ArrayList<>();
            for (SavedProjector p : projectors) {
                if (GgufSelection.isCompatible(model.familyId, model.embeddingDim,
                        p.familyId, p.embeddingDim)) {
                    matches.add(p);
                }
            }
            matches.sort((a, b) -> Long.compare(b.addedAt, a.addedAt));
            return Collections.unmodifiableList(matches);
        }

        public List<SavedProjector> incompatibleProjectorsFor(SavedModel model) {
            if (model == null) return projectors;
            ArrayList<SavedProjector> others = new ArrayList<>();
            for (SavedProjector p : projectors) {
                if (!GgufSelection.isCompatible(model.familyId, model.embeddingDim,
                        p.familyId, p.embeddingDim)) {
                    others.add(p);
                }
            }
            others.sort((a, b) -> Long.compare(b.addedAt, a.addedAt));
            return Collections.unmodifiableList(others);
        }

        public Modality effectiveModalityFor(SavedModel model) {
            SavedProjector p = resolveEffectiveProjector(model);
            return p == null ? Modality.TEXT : p.modality;
        }

        public Set<String> allExternalUris() {
            LinkedHashSet<String> uris = new LinkedHashSet<>();
            for (SavedModel m : models) {
                if (m.source == Source.EXTERNAL_URI && !m.pathOrUri.isEmpty()) uris.add(m.pathOrUri);
            }
            for (SavedProjector p : projectors) {
                if (p.source == Source.EXTERNAL_URI && !p.pathOrUri.isEmpty()) uris.add(p.pathOrUri);
            }
            return Collections.unmodifiableSet(uris);
        }
    }

    private final SharedPreferences prefs;

    public ModelLibraryStore(SharedPreferences mainPrefs) {
        this.prefs = mainPrefs;
    }

    public synchronized Snapshot snapshot() {
        return readState();
    }

    /**
     * Ensures legacy {@code MainActivity} single-slot preferences and remembered
     * {@link ExternalModelStore} URIs are represented in the unified library.
     */
    public synchronized Snapshot reconcile(ExternalModelStore externalStore) {
        MutableState state = readMutableState();
        boolean changed = false;

        String legacyModel = prefs.getString("model", "");
        String legacyModelName = prefs.getString("model_name", "");
        String legacyMmproj = prefs.getString("mmproj", "");
        String legacyProjName = prefs.getString("projector_name", "");

        if (legacyModel != null && !legacyModel.isEmpty()) {
            SavedModel existing = state.findModelByPathOrUri(legacyModel);
            if (existing == null) {
                Source src = isContentUri(legacyModel) ? Source.EXTERNAL_URI : Source.IMPORTED;
                long size = src == Source.IMPORTED ? safeFileLength(legacyModel) : -1L;
                GgufSelection.MetadataSummary meta = src == Source.IMPORTED
                        ? safeInspectSummary(new File(legacyModel)) : null;
                existing = new SavedModel(
                        UUID.randomUUID().toString(),
                        src,
                        legacyModel,
                        legacyModelName,
                        size,
                        meta == null ? "" : meta.familyId,
                        meta == null ? "" : meta.familyLabel,
                        meta == null ? 0L : meta.embeddingDim,
                        ProjectorPreference.AUTO,
                        "",
                        System.currentTimeMillis());
                state.models.add(0, existing);
                if (state.defaultModelId.isEmpty()) {
                    state.defaultModelId = existing.id;
                }
                changed = true;
            } else if (state.defaultModelId.isEmpty()) {
                state.defaultModelId = existing.id;
                changed = true;
            }

            if (legacyMmproj != null && !legacyMmproj.isEmpty()) {
                SavedProjector proj = state.findProjectorByPathOrUri(legacyMmproj);
                if (proj == null) {
                    Source src = isContentUri(legacyMmproj) ? Source.EXTERNAL_URI : Source.IMPORTED;
                    long size = src == Source.IMPORTED ? safeFileLength(legacyMmproj) : -1L;
                    GgufSelection.MetadataSummary meta = src == Source.IMPORTED
                            ? safeInspectSummary(new File(legacyMmproj)) : null;
                    Modality mod = meta == null ? Modality.VISION
                            : Modality.fromFlags(meta.hasVision, meta.hasAudio);
                    if (mod == Modality.TEXT) mod = Modality.VISION;
                    proj = new SavedProjector(
                            UUID.randomUUID().toString(),
                            src,
                            legacyMmproj,
                            legacyProjName,
                            size,
                            meta == null ? "" : meta.familyId,
                            meta == null ? "" : meta.familyLabel,
                            meta == null ? 0L : meta.embeddingDim,
                            mod,
                            System.currentTimeMillis());
                    state.projectors.add(0, proj);
                    changed = true;
                }
                if (existing.projectorPreference == ProjectorPreference.AUTO
                        && existing.projectorId.isEmpty()) {
                    state.replaceModel(existing.withPairing(ProjectorPreference.EXPLICIT, proj.id));
                    changed = true;
                }
            }
        }

        if (externalStore != null) {
            List<ExternalModelStore.Entry> entries = externalStore.list();
            for (ExternalModelStore.Entry entry : entries) {
                if (entry.uri == null || entry.uri.isEmpty()) continue;
                if (entry.projector) {
                    if (state.findProjectorByPathOrUri(entry.uri) == null) {
                        state.projectors.add(new SavedProjector(
                                UUID.randomUUID().toString(),
                                Source.EXTERNAL_URI,
                                entry.uri,
                                entry.displayName,
                                -1L,
                                "",
                                "",
                                0L,
                                Modality.VISION,
                                System.currentTimeMillis()));
                        changed = true;
                    }
                } else {
                    if (state.findModelByPathOrUri(entry.uri) == null) {
                        SavedModel m = new SavedModel(
                                UUID.randomUUID().toString(),
                                Source.EXTERNAL_URI,
                                entry.uri,
                                entry.displayName,
                                -1L,
                                "",
                                "",
                                0L,
                                ProjectorPreference.AUTO,
                                "",
                                System.currentTimeMillis());
                        state.models.add(m);
                        if (state.defaultModelId.isEmpty()) {
                            state.defaultModelId = m.id;
                        }
                        changed = true;
                    }
                }
            }
        }

        if (!state.defaultModelId.isEmpty() && state.findModelById(state.defaultModelId) == null) {
            state.defaultModelId = state.models.isEmpty() ? "" : state.models.get(0).id;
            changed = true;
        }
        if (state.defaultModelId.isEmpty() && !state.models.isEmpty()) {
            state.defaultModelId = state.models.get(0).id;
            changed = true;
        }

        if (changed) {
            persistAndSync(state);
        }
        return state.toSnapshot();
    }

    public synchronized SavedModel upsertModel(Source source, String pathOrUri, String displayName,
                                              long sizeBytes, GgufSelection.MetadataSummary meta,
                                              long nowMs) {
        MutableState state = readMutableState();
        String famId = meta == null ? "" : meta.familyId;
        String famLabel = meta == null ? "" : meta.familyLabel;
        long dim = meta == null ? 0L : meta.embeddingDim;
        SavedModel existing = state.findModelByPathOrUri(pathOrUri);
        SavedModel saved;
        if (existing != null) {
            saved = existing.withMetadata(displayName, sizeBytes, famId, famLabel, dim, nowMs);
            state.replaceModel(saved);
        } else {
            saved = new SavedModel(UUID.randomUUID().toString(), source, pathOrUri, displayName,
                    sizeBytes, famId, famLabel, dim, ProjectorPreference.AUTO, "", nowMs);
            state.models.add(0, saved);
        }
        if (state.defaultModelId.isEmpty()
                || state.startupDefaultMode == StartupDefaultMode.LAST_LOADED) {
            state.defaultModelId = saved.id;
        }
        persistAndSync(state);
        return saved;
    }

    public synchronized SavedProjector upsertProjector(Source source, String pathOrUri,
                                                      String displayName, long sizeBytes,
                                                      GgufSelection.MetadataSummary meta,
                                                      long nowMs) {
        MutableState state = readMutableState();
        String famId = meta == null ? "" : meta.familyId;
        String famLabel = meta == null ? "" : meta.familyLabel;
        long dim = meta == null ? 0L : meta.embeddingDim;
        Modality mod = meta == null ? Modality.VISION
                : Modality.fromFlags(meta.hasVision, meta.hasAudio);
        if (mod == Modality.TEXT) mod = Modality.VISION;

        SavedProjector existing = state.findProjectorByPathOrUri(pathOrUri);
        SavedProjector saved;
        if (existing != null) {
            saved = existing.withMetadata(displayName, sizeBytes, famId, famLabel, dim, mod, nowMs);
            state.replaceProjector(saved);
        } else {
            saved = new SavedProjector(UUID.randomUUID().toString(), source, pathOrUri, displayName,
                    sizeBytes, famId, famLabel, dim, mod, nowMs);
            state.projectors.add(0, saved);
        }
        persistAndSync(state);
        return saved;
    }

    public synchronized Snapshot markModelLoaded(String modelId, long nowMs) {
        MutableState state = readMutableState();
        SavedModel model = state.findModelById(modelId);
        if (model != null) {
            state.replaceModel(model.withLastUsedAt(nowMs));
            if (state.defaultModelId.isEmpty()
                    || state.startupDefaultMode == StartupDefaultMode.LAST_LOADED) {
                state.defaultModelId = model.id;
            }
            persistAndSync(state);
        }
        return state.toSnapshot();
    }

    public synchronized Snapshot setModelProjector(String modelId, ProjectorPreference pref,
                                                   String projectorId) {
        MutableState state = readMutableState();
        SavedModel model = state.findModelById(modelId);
        if (model != null) {
            String resolvedProjId = pref == ProjectorPreference.EXPLICIT && projectorId != null
                    ? projectorId : "";
            state.replaceModel(model.withPairing(pref, resolvedProjId));
            persistAndSync(state);
        }
        return state.toSnapshot();
    }

    public synchronized Snapshot setDefaultModel(String modelId) {
        MutableState state = readMutableState();
        if (state.findModelById(modelId) != null) {
            state.defaultModelId = modelId;
            persistAndSync(state);
        }
        return state.toSnapshot();
    }

    public synchronized Snapshot setStartupDefaultMode(StartupDefaultMode mode,
                                                       String currentlyLoadedPathOrUri) {
        MutableState state = readMutableState();
        state.startupDefaultMode = mode == null ? StartupDefaultMode.PINNED : mode;
        if (state.startupDefaultMode == StartupDefaultMode.LAST_LOADED
                && currentlyLoadedPathOrUri != null && !currentlyLoadedPathOrUri.isEmpty()) {
            SavedModel loaded = state.findModelByPathOrUri(currentlyLoadedPathOrUri);
            if (loaded != null) {
                state.defaultModelId = loaded.id;
            }
        }
        persistAndSync(state);
        return state.toSnapshot();
    }

    public synchronized SavedModel removeModel(String modelId) {
        MutableState state = readMutableState();
        SavedModel removed = null;
        for (int i = 0; i < state.models.size(); i++) {
            if (state.models.get(i).id.equals(modelId)) {
                removed = state.models.remove(i);
                break;
            }
        }
        if (removed == null) return null;
        if (removed.id.equals(state.defaultModelId)) {
            SavedModel next = null;
            for (SavedModel candidate : state.models) {
                if (next == null || candidate.lastUsedAt > next.lastUsedAt) next = candidate;
            }
            state.defaultModelId = next == null ? "" : next.id;
        }
        persistAndSync(state);
        return removed;
    }

    public synchronized SavedProjector removeProjector(String projectorId) {
        MutableState state = readMutableState();
        SavedProjector removed = null;
        for (int i = 0; i < state.projectors.size(); i++) {
            if (state.projectors.get(i).id.equals(projectorId)) {
                removed = state.projectors.remove(i);
                break;
            }
        }
        if (removed == null) return null;
        for (int i = 0; i < state.models.size(); i++) {
            SavedModel m = state.models.get(i);
            if (m.projectorPreference == ProjectorPreference.EXPLICIT
                    && projectorId.equals(m.projectorId)) {
                state.models.set(i, m.withPairing(ProjectorPreference.TEXT_ONLY, ""));
            }
        }
        persistAndSync(state);
        return removed;
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0L) return "";
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024.0) {
            return String.format(Locale.US, "%.2f GB", mb / 1024.0);
        }
        if (mb >= 10.0) {
            return String.format(Locale.US, "%.0f MB", mb);
        }
        return String.format(Locale.US, "%.1f MB", Math.max(0.1, mb));
    }

    private Snapshot readState() {
        return readMutableState().toSnapshot();
    }

    private MutableState readMutableState() {
        MutableState state = new MutableState();
        state.startupDefaultMode = StartupDefaultMode.fromWire(
                prefs.getString(KEY_STARTUP_DEFAULT_MODE, "PINNED"));
        String json = prefs.getString(KEY_LIBRARY_JSON, "");
        if (json == null || json.trim().isEmpty()) {
            return state;
        }
        try {
            JSONObject root = new JSONObject(json);
            state.defaultModelId = root.optString("defaultModelId", "");
            if (root.has("startupDefaultMode")) {
                state.startupDefaultMode = StartupDefaultMode.fromWire(
                        root.optString("startupDefaultMode", state.startupDefaultMode.name()));
            }
            JSONArray models = root.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject item = models.optJSONObject(i);
                    if (item == null) continue;
                    String pathOrUri = item.optString("pathOrUri", "");
                    if (pathOrUri.isEmpty()) continue;
                    state.models.add(new SavedModel(
                            item.optString("id", ""),
                            Source.fromWire(item.optString("source", "IMPORTED")),
                            pathOrUri,
                            item.optString("displayName", ""),
                            item.optLong("sizeBytes", -1L),
                            item.optString("familyId", ""),
                            item.optString("familyLabel", ""),
                            item.optLong("embeddingDim", 0L),
                            ProjectorPreference.fromWire(item.optString("projectorPreference", "AUTO")),
                            item.optString("projectorId", ""),
                            item.optLong("lastUsedAt", 0L)));
                }
            }
            JSONArray projectors = root.optJSONArray("projectors");
            if (projectors != null) {
                for (int i = 0; i < projectors.length(); i++) {
                    JSONObject item = projectors.optJSONObject(i);
                    if (item == null) continue;
                    String pathOrUri = item.optString("pathOrUri", "");
                    if (pathOrUri.isEmpty()) continue;
                    state.projectors.add(new SavedProjector(
                            item.optString("id", ""),
                            Source.fromWire(item.optString("source", "IMPORTED")),
                            pathOrUri,
                            item.optString("displayName", ""),
                            item.optLong("sizeBytes", -1L),
                            item.optString("familyId", ""),
                            item.optString("familyLabel", ""),
                            item.optLong("embeddingDim", 0L),
                            Modality.fromWire(item.optString("modality", "VISION")),
                            item.optLong("addedAt", 0L)));
                }
            }
        } catch (Exception ignored) {
            return new MutableState();
        }
        state.models.sort(Comparator.comparingLong((SavedModel m) -> m.lastUsedAt).reversed());
        return state;
    }

    private void persistAndSync(MutableState state) {
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("defaultModelId", state.defaultModelId);
            root.put("startupDefaultMode", state.startupDefaultMode.name());
            JSONArray modelsArray = new JSONArray();
            for (SavedModel m : state.models) {
                JSONObject obj = new JSONObject();
                obj.put("id", m.id);
                obj.put("source", m.source.name());
                obj.put("pathOrUri", m.pathOrUri);
                obj.put("displayName", m.displayName);
                obj.put("sizeBytes", m.sizeBytes);
                obj.put("familyId", m.familyId);
                obj.put("familyLabel", m.familyLabel);
                obj.put("embeddingDim", m.embeddingDim);
                obj.put("projectorPreference", m.projectorPreference.name());
                obj.put("projectorId", m.projectorId);
                obj.put("lastUsedAt", m.lastUsedAt);
                modelsArray.put(obj);
            }
            root.put("models", modelsArray);

            JSONArray projectorsArray = new JSONArray();
            for (SavedProjector p : state.projectors) {
                JSONObject obj = new JSONObject();
                obj.put("id", p.id);
                obj.put("source", p.source.name());
                obj.put("pathOrUri", p.pathOrUri);
                obj.put("displayName", p.displayName);
                obj.put("sizeBytes", p.sizeBytes);
                obj.put("familyId", p.familyId);
                obj.put("familyLabel", p.familyLabel);
                obj.put("embeddingDim", p.embeddingDim);
                obj.put("modality", p.modality.name());
                obj.put("addedAt", p.addedAt);
                projectorsArray.put(obj);
            }
            root.put("projectors", projectorsArray);
        } catch (Exception ignored) { }

        Snapshot snapshot = state.toSnapshot();
        SavedModel defaultModel = snapshot.defaultModel();
        SavedProjector defaultProj = defaultModel == null
                ? null : snapshot.resolveEffectiveProjector(defaultModel);

        SharedPreferences.Editor editor = prefs.edit()
                .putString(KEY_LIBRARY_JSON, root.toString())
                .putString(KEY_STARTUP_DEFAULT_MODE, state.startupDefaultMode.name());
        if (defaultModel == null) {
            editor.remove("model").remove("model_name").remove("mmproj").remove("projector_name");
        } else {
            editor.putString("model", defaultModel.pathOrUri)
                    .putString("model_name", defaultModel.displayName);
            if (defaultProj == null) {
                editor.remove("mmproj").remove("projector_name");
            } else {
                editor.putString("mmproj", defaultProj.pathOrUri)
                        .putString("projector_name", defaultProj.displayName);
            }
        }
        editor.apply();
    }

    private static boolean isContentUri(String value) {
        return value != null && value.startsWith("content:");
    }

    private static String fallbackName(String pathOrUri, String def) {
        if (pathOrUri == null || pathOrUri.isEmpty()) return def;
        if (isContentUri(pathOrUri)) return def;
        String name = new File(pathOrUri).getName();
        return name.isEmpty() ? def : name;
    }

    private static long safeFileLength(String path) {
        try {
            File f = new File(path);
            return f.isFile() ? f.length() : -1L;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static GgufSelection.MetadataSummary safeInspectSummary(File file) {
        try {
            return file.isFile() ? GgufSelection.inspectSummary(file) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final class MutableState {
        final List<SavedModel> models = new ArrayList<>();
        final List<SavedProjector> projectors = new ArrayList<>();
        String defaultModelId = "";
        StartupDefaultMode startupDefaultMode = StartupDefaultMode.PINNED;

        SavedModel findModelById(String id) {
            for (SavedModel m : models) if (m.id.equals(id)) return m;
            return null;
        }

        SavedModel findModelByPathOrUri(String pathOrUri) {
            for (SavedModel m : models) if (m.pathOrUri.equals(pathOrUri)) return m;
            return null;
        }

        SavedProjector findProjectorByPathOrUri(String pathOrUri) {
            for (SavedProjector p : projectors) if (p.pathOrUri.equals(pathOrUri)) return p;
            return null;
        }

        void replaceModel(SavedModel updated) {
            for (int i = 0; i < models.size(); i++) {
                if (models.get(i).id.equals(updated.id)) {
                    models.set(i, updated);
                    return;
                }
            }
            models.add(0, updated);
        }

        void replaceProjector(SavedProjector updated) {
            for (int i = 0; i < projectors.size(); i++) {
                if (projectors.get(i).id.equals(updated.id)) {
                    projectors.set(i, updated);
                    return;
                }
            }
            projectors.add(0, updated);
        }

        Snapshot toSnapshot() {
            return new Snapshot(models, projectors, defaultModelId, startupDefaultMode);
        }
    }
}
