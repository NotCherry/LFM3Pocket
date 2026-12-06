package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class ModelLibraryStoreTest {
    @Test
    public void multiModelAndProjectorPersistenceSurvivesReload() {
        MutablePreferences prefs = new MutablePreferences();
        ModelLibraryStore store = new ModelLibraryStore(prefs);

        ModelLibraryStore.SavedModel m1 = store.upsertModel(
                ModelLibraryStore.Source.EXTERNAL_URI,
                "content://docs/omni-2b.gguf",
                "LFM3-Omni-2B.gguf",
                1_200_000_000L,
                new GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
                100L);
        ModelLibraryStore.SavedProjector p1 = store.upsertProjector(
                ModelLibraryStore.Source.EXTERNAL_URI,
                "content://docs/mmproj-omni-2b.gguf",
                "mmproj-Omni-2B.gguf",
                320_000_000L,
                new GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, true),
                110L);
        store.setModelProjector(m1.id, ModelLibraryStore.ProjectorPreference.EXPLICIT, p1.id);

        ModelLibraryStore.SavedModel m2 = store.upsertModel(
                ModelLibraryStore.Source.IMPORTED,
                "/data/app/models/text-1.7b.gguf",
                "LFM3-1.7B.gguf",
                900_000_000L,
                new GgufSelection.MetadataSummary("lfm3", "1.7b", "LFM3 1.7B", 1536L, false, false),
                200L);

        ModelLibraryStore reloaded = new ModelLibraryStore(prefs);
        ModelLibraryStore.Snapshot snap = reloaded.snapshot();
        assertEquals(2, snap.models.size());
        assertEquals(1, snap.projectors.size());

        ModelLibraryStore.SavedModel restoredM1 = snap.findModelById(m1.id);
        ModelLibraryStore.SavedModel restoredM2 = snap.findModelById(m2.id);
        assertNotNull(restoredM1);
        assertNotNull(restoredM2);
        assertEquals(p1.id, snap.resolveEffectiveProjector(restoredM1).id);
        assertNull(snap.resolveEffectiveProjector(restoredM2));
        assertEquals(ModelLibraryStore.Modality.OMNI, snap.effectiveModalityFor(restoredM1));
        assertEquals(ModelLibraryStore.Modality.TEXT, snap.effectiveModalityFor(restoredM2));
    }

    @Test
    public void startupDefaultModePinnedVsLastLoadedAndLegacySync() {
        MutablePreferences prefs = new MutablePreferences();
        ModelLibraryStore store = new ModelLibraryStore(prefs);

        ModelLibraryStore.SavedModel m1 = store.upsertModel(
                ModelLibraryStore.Source.EXTERNAL_URI,
                "content://docs/first.gguf",
                "First.gguf",
                500L,
                new GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
                10L);
        ModelLibraryStore.SavedProjector p1 = store.upsertProjector(
                ModelLibraryStore.Source.EXTERNAL_URI,
                "content://docs/first-mmproj.gguf",
                "First-mmproj.gguf",
                100L,
                new GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, false),
                15L);
        store.setModelProjector(m1.id, ModelLibraryStore.ProjectorPreference.EXPLICIT, p1.id);

        assertEquals(m1.id, store.snapshot().defaultModelId);
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""));
        assertEquals("content://docs/first-mmproj.gguf", prefs.getString("mmproj", ""));

        // Default mode is PINNED: adding/loading a second model keeps m1 as startup default.
        ModelLibraryStore.SavedModel m2 = store.upsertModel(
                ModelLibraryStore.Source.IMPORTED,
                "/models/second.gguf",
                "Second.gguf",
                600L,
                null,
                20L);
        assertEquals(ModelLibraryStore.StartupDefaultMode.PINNED, store.snapshot().startupDefaultMode);
        assertEquals(m1.id, store.snapshot().defaultModelId);
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""));
        assertEquals("content://docs/first-mmproj.gguf", prefs.getString("mmproj", ""));

        // Switch to LAST_LOADED while m2 is currently loaded: default updates to m2.
        store.setStartupDefaultMode(ModelLibraryStore.StartupDefaultMode.LAST_LOADED, m2.pathOrUri);
        assertEquals(m2.id, store.snapshot().defaultModelId);
        assertEquals("/models/second.gguf", prefs.getString("model", ""));
        assertEquals("", prefs.getString("mmproj", ""));

        // Pin back to m1 in PINNED mode, then mark m2 loaded -> m1 stays default.
        store.setStartupDefaultMode(ModelLibraryStore.StartupDefaultMode.PINNED, m2.pathOrUri);
        store.setDefaultModel(m1.id);
        store.markModelLoaded(m2.id, 30L);
        assertEquals(m1.id, store.snapshot().defaultModelId);
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""));
    }

    @Test
    public void autoMatchingPairsCompatibleProjectorsAndRespectsTextOnlyDetach() {
        MutablePreferences prefs = new MutablePreferences();
        ModelLibraryStore store = new ModelLibraryStore(prefs);

        ModelLibraryStore.SavedProjector vlProj = store.upsertProjector(
                ModelLibraryStore.Source.IMPORTED,
                "/models/mmproj-vl.gguf",
                "mmproj-VL-1.6B.gguf",
                200L,
                new GgufSelection.MetadataSummary("clip", "vl1.6b", "LFM3-VL 1.6B", 2048L, true, false),
                10L);
        ModelLibraryStore.SavedModel vlModel = store.upsertModel(
                ModelLibraryStore.Source.IMPORTED,
                "/models/vl-1.6b.gguf",
                "LFM3-VL-1.6B.gguf",
                800L,
                new GgufSelection.MetadataSummary("lfm3", "vl1.6b", "LFM3-VL 1.6B", 2048L, false, false),
                20L);
        ModelLibraryStore.SavedModel otherModel = store.upsertModel(
                ModelLibraryStore.Source.IMPORTED,
                "/models/omni-2b.gguf",
                "LFM3-Omni-2B.gguf",
                1200L,
                new GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
                30L);

        ModelLibraryStore.Snapshot snap = store.snapshot();
        assertTrue(snap.isAutoMatchedProjector(vlModel));
        assertEquals(vlProj.id, snap.resolveEffectiveProjector(vlModel).id);
        assertFalse(snap.isAutoMatchedProjector(otherModel));
        assertNull(snap.resolveEffectiveProjector(otherModel));

        // Explicit TEXT_ONLY detach suppresses auto-match.
        store.setModelProjector(vlModel.id, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "");
        snap = store.snapshot();
        assertFalse(snap.isAutoMatchedProjector(snap.findModelById(vlModel.id)));
        assertNull(snap.resolveEffectiveProjector(snap.findModelById(vlModel.id)));
    }

    @Test
    public void reconcilesLegacyPrefsAndExternalStoreAndPromotesOnRemove() {
        MutablePreferences prefs = new MutablePreferences();
        prefs.edit()
                .putString("model", "/legacy/model.gguf")
                .putString("model_name", "Legacy Model")
                .putString("mmproj", "/legacy/mmproj.gguf")
                .putString("projector_name", "Legacy Projector")
                .apply();

        MutablePreferences extPrefs = new MutablePreferences();
        ExternalModelStore external = new ExternalModelStore(extPrefs);
        try {
            external.remember("content://ext/model2.gguf", "External Model 2", false, java.util.Collections.emptySet());
            external.remember("content://ext/proj2.gguf", "External Proj 2", true, java.util.Collections.emptySet());
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        ModelLibraryStore store = new ModelLibraryStore(prefs);
        ModelLibraryStore.Snapshot snap = store.reconcile(external);
        assertEquals(2, snap.models.size());
        assertEquals(2, snap.projectors.size());
        ModelLibraryStore.SavedModel legacy = snap.findModelByPathOrUri("/legacy/model.gguf");
        assertNotNull(legacy);
        assertEquals(legacy.id, snap.defaultModelId);
        assertEquals("/legacy/mmproj.gguf", snap.resolveEffectiveProjector(legacy).pathOrUri);

        // Removing paired projector switches legacy model to TEXT_ONLY and clears mmproj pref.
        ModelLibraryStore.SavedProjector legacyProj = snap.findProjectorByPathOrUri("/legacy/mmproj.gguf");
        assertNotNull(legacyProj);
        store.removeProjector(legacyProj.id);
        assertEquals("", prefs.getString("mmproj", ""));

        // Removing default model promotes remaining model; removing last clears legacy prefs.
        store.removeModel(legacy.id);
        assertEquals("content://ext/model2.gguf", prefs.getString("model", ""));
        ModelLibraryStore.SavedModel second = store.snapshot().findModelByPathOrUri("content://ext/model2.gguf");
        assertNotNull(second);
        store.removeModel(second.id);
        assertEquals("", prefs.getString("model", ""));
        assertTrue(store.snapshot().models.isEmpty());
    }

    @Test
    public void formatSizeProducesReadableMbAndGbLabels() {
        assertEquals("", ModelLibraryStore.formatSize(-1L));
        assertEquals("", ModelLibraryStore.formatSize(0L));
        assertEquals("512 MB", ModelLibraryStore.formatSize(512L * 1024L * 1024L));
        assertEquals("1.50 GB", ModelLibraryStore.formatSize((long) (1.5 * 1024.0 * 1024.0 * 1024.0)));
    }

    private static final class MutablePreferences implements SharedPreferences {
        final Map<String, String> strings = new HashMap<>();
        @Override public Map<String, ?> getAll() { return strings; }
        @Override public String getString(String key, String defValue) { return strings.getOrDefault(key, defValue); }
        @Override public Set<String> getStringSet(String key, Set<String> defValues) { return defValues; }
        @Override public int getInt(String key, int defValue) { return defValue; }
        @Override public long getLong(String key, long defValue) { return defValue; }
        @Override public float getFloat(String key, float defValue) { return defValue; }
        @Override public boolean getBoolean(String key, boolean defValue) { return defValue; }
        @Override public boolean contains(String key) { return strings.containsKey(key); }
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, String> pending = new HashMap<>(strings);
                @Override public Editor putString(String key, String value) { pending.put(key, value); return this; }
                @Override public Editor putStringSet(String key, Set<String> values) { return this; }
                @Override public Editor putInt(String key, int value) { return this; }
                @Override public Editor putLong(String key, long value) { return this; }
                @Override public Editor putFloat(String key, float value) { return this; }
                @Override public Editor putBoolean(String key, boolean value) { return this; }
                @Override public Editor remove(String key) { pending.remove(key); return this; }
                @Override public Editor clear() { pending.clear(); return this; }
                @Override public boolean commit() { strings.clear(); strings.putAll(pending); return true; }
                @Override public void apply() { commit(); }
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }
    }
}
