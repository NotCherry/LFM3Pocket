package com.notcherry.lfm3pocket

import android.content.SharedPreferences
import android.content.SharedPreferences.Editor
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class ModelLibraryStoreTest {

    @Before
    fun resetCache() {
        ModelLibraryStore.clearCacheForTests()
    }

    @Test
    fun multiModelAndProjectorPersistenceSurvivesReload() {
        val prefs = MutablePreferences()
        val store = ModelLibraryStore(prefs)

        val m1 = store.upsertModel(
            ModelLibraryStore.Source.EXTERNAL_URI,
            "content://docs/omni-2b.gguf",
            "LFM3-Omni-2B.gguf",
            1_200_000_000L,
            GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
            100L,
        )
        val p1 = store.upsertProjector(
            ModelLibraryStore.Source.EXTERNAL_URI,
            "content://docs/mmproj-omni-2b.gguf",
            "mmproj-Omni-2B.gguf",
            320_000_000L,
            GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, true),
            110L,
        )
        store.setModelProjector(m1.id, ModelLibraryStore.ProjectorPreference.EXPLICIT, p1.id)

        val m2 = store.upsertModel(
            ModelLibraryStore.Source.IMPORTED,
            "/data/app/models/text-1.7b.gguf",
            "LFM3-1.7B.gguf",
            900_000_000L,
            GgufSelection.MetadataSummary("lfm3", "1.7b", "LFM3 1.7B", 1536L, false, false),
            200L,
        )

        ModelLibraryStore.clearCacheForTests()
        val snap = ModelLibraryStore(prefs).snapshot()
        assertEquals(2, snap.models.size)
        assertEquals(1, snap.projectors.size)
        assertEquals(900_000_000L, snap.totalImportedBytes())

        val restoredM1 = snap.findModelById(m1.id)
        val restoredM2 = snap.findModelById(m2.id)
        assertNotNull(restoredM1)
        assertNotNull(restoredM2)
        assertEquals(p1.id, snap.resolveEffectiveProjector(restoredM1)?.id)
        assertNull(snap.resolveEffectiveProjector(restoredM2))
        assertEquals(ModelLibraryStore.Modality.OMNI, snap.effectiveModalityFor(restoredM1))
        assertEquals(ModelLibraryStore.Modality.TEXT, snap.effectiveModalityFor(restoredM2))
    }

    @Test
    fun startupDefaultModePinnedVsLastLoadedAndLegacySync() {
        val prefs = MutablePreferences()
        val store = ModelLibraryStore(prefs)

        val m1 = store.upsertModel(
            ModelLibraryStore.Source.EXTERNAL_URI,
            "content://docs/first.gguf",
            "First.gguf",
            500L,
            GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
            10L,
        )
        val p1 = store.upsertProjector(
            ModelLibraryStore.Source.EXTERNAL_URI,
            "content://docs/first-mmproj.gguf",
            "First-mmproj.gguf",
            100L,
            GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, false),
            15L,
        )
        store.setModelProjector(m1.id, ModelLibraryStore.ProjectorPreference.EXPLICIT, p1.id)

        assertEquals(m1.id, store.snapshot().defaultModelId)
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""))
        assertEquals("content://docs/first-mmproj.gguf", prefs.getString("mmproj", ""))

        val m2 = store.upsertModel(
            ModelLibraryStore.Source.IMPORTED,
            "/models/second.gguf",
            "Second.gguf",
            600L,
            null,
            20L,
        )
        assertEquals(ModelLibraryStore.StartupDefaultMode.PINNED, store.snapshot().startupDefaultMode)
        assertEquals(m1.id, store.snapshot().defaultModelId)
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""))
        assertEquals("content://docs/first-mmproj.gguf", prefs.getString("mmproj", ""))

        store.setStartupDefaultMode(ModelLibraryStore.StartupDefaultMode.LAST_LOADED, m2.pathOrUri)
        assertEquals(m2.id, store.snapshot().defaultModelId)
        assertEquals("/models/second.gguf", prefs.getString("model", ""))
        assertEquals("", prefs.getString("mmproj", ""))

        store.setStartupDefaultMode(ModelLibraryStore.StartupDefaultMode.PINNED, m2.pathOrUri)
        store.setDefaultModel(m1.id)
        store.markModelLoaded(m2.id, 30L)
        assertEquals(m1.id, store.snapshot().defaultModelId)
        assertEquals("content://docs/first.gguf", prefs.getString("model", ""))
    }

    @Test
    fun autoModeRemainsAutoAcrossRepeatedReconcileCalls() {
        val prefs = MutablePreferences()
        val store = ModelLibraryStore(prefs)

        val proj = store.upsertProjector(
            ModelLibraryStore.Source.IMPORTED,
            "/models/mmproj-omni-old.gguf",
            "mmproj-Omni-2B-old.gguf",
            200L,
            GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, true),
            10L,
        )
        val model = store.upsertModel(
            ModelLibraryStore.Source.IMPORTED,
            "/models/omni-2b.gguf",
            "LFM3-Omni-2B.gguf",
            1200L,
            GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
            20L,
        )
        // Outward sync wrote the auto-matched projector into legacy `mmproj`.
        assertEquals(proj.pathOrUri, prefs.getString("mmproj", ""))
        assertEquals(ModelLibraryStore.ProjectorPreference.AUTO, store.snapshot().findModelById(model.id)?.projectorPreference)

        // Repeated reconcile() calls must NOT turn AUTO into EXPLICIT.
        val afterReconcile = store.reconcile(null)
        assertEquals(
            ModelLibraryStore.ProjectorPreference.AUTO,
            afterReconcile.findModelById(model.id)?.projectorPreference,
        )

        // Adding a newer compatible projector automatically pairs it since model stayed AUTO.
        val newerProj = store.upsertProjector(
            ModelLibraryStore.Source.IMPORTED,
            "/models/mmproj-omni-new.gguf",
            "mmproj-Omni-2B-new.gguf",
            210L,
            GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, true, true),
            30L,
        )
        assertEquals(newerProj.id, store.snapshot().resolveEffectiveProjector(model)?.id)
    }

    @Test
    fun autoMatchingPairsCompatibleProjectorsAndRespectsTextOnlyDetach() {
        val prefs = MutablePreferences()
        val store = ModelLibraryStore(prefs)

        val vlProj = store.upsertProjector(
            ModelLibraryStore.Source.IMPORTED,
            "/models/mmproj-vl.gguf",
            "mmproj-VL-1.6B.gguf",
            200L,
            GgufSelection.MetadataSummary("clip", "vl1.6b", "LFM3-VL 1.6B", 2048L, true, false),
            10L,
        )
        val vlModel = store.upsertModel(
            ModelLibraryStore.Source.IMPORTED,
            "/models/vl-1.6b.gguf",
            "LFM3-VL-1.6B.gguf",
            800L,
            GgufSelection.MetadataSummary("lfm3", "vl1.6b", "LFM3-VL 1.6B", 2048L, false, false),
            20L,
        )
        val otherModel = store.upsertModel(
            ModelLibraryStore.Source.IMPORTED,
            "/models/omni-2b.gguf",
            "LFM3-Omni-2B.gguf",
            1200L,
            GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
            30L,
        )

        var snap = store.snapshot()
        assertTrue(snap.isAutoMatchedProjector(vlModel))
        assertEquals(vlProj.id, snap.resolveEffectiveProjector(vlModel)?.id)
        assertFalse(snap.isAutoMatchedProjector(otherModel))
        assertNull(snap.resolveEffectiveProjector(otherModel))

        store.setModelProjector(vlModel.id, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "")
        snap = store.snapshot()
        assertFalse(snap.isAutoMatchedProjector(snap.findModelById(vlModel.id)))
        assertNull(snap.resolveEffectiveProjector(snap.findModelById(vlModel.id)))
    }

    @Test
    fun reconcilesLegacyPrefsAndExternalStoreAndPromotesOnRemove() {
        val prefs = MutablePreferences()
        prefs.edit()
            .putString("model", "/legacy/model.gguf")
            .putString("model_name", "Legacy Model")
            .putString("mmproj", "/legacy/mmproj.gguf")
            .putString("projector_name", "Legacy Projector")
            .apply()

        val extPrefs = MutablePreferences()
        val external = ExternalModelStore(extPrefs)
        external.remember("content://ext/model2.gguf", "External Model 2", false, emptySet())
        external.remember("content://ext/proj2.gguf", "External Proj 2", true, emptySet())

        val store = ModelLibraryStore(prefs)
        val snap = store.reconcile(external)
        assertEquals(2, snap.models.size)
        assertEquals(2, snap.projectors.size)
        val legacy = snap.findModelByPathOrUri("/legacy/model.gguf")
        assertNotNull(legacy)
        assertEquals(legacy!!.id, snap.defaultModelId)
        assertEquals("/legacy/mmproj.gguf", snap.resolveEffectiveProjector(legacy)?.pathOrUri)

        // Removing explicitly paired projector reverts model to AUTO (not TEXT_ONLY) and clears mmproj.
        val legacyProj = snap.findProjectorByPathOrUri("/legacy/mmproj.gguf")!!
        store.removeProjector(legacyProj.id)
        assertEquals(
            ModelLibraryStore.ProjectorPreference.AUTO,
            store.snapshot().findModelById(legacy.id)?.projectorPreference,
        )
        assertEquals("", prefs.getString("mmproj", ""))

        // Removing default model promotes remaining model; removing last clears legacy prefs.
        store.removeModel(legacy.id)
        assertEquals("content://ext/model2.gguf", prefs.getString("model", ""))
        val second = store.snapshot().findModelByPathOrUri("content://ext/model2.gguf")!!
        store.removeModel(second.id)
        assertEquals("", prefs.getString("model", ""))
        assertTrue(store.snapshot().models.isEmpty())
    }

    @Test
    fun corruptJsonCreatesBackupWithoutWipingLegacyPrefs() {
        val prefs = MutablePreferences()
        prefs.edit()
            .putString("model", "/safe/model.gguf")
            .putString("model_name", "Safe Model")
            .putString(ModelLibraryStore.KEY_LIBRARY_JSON, "{corrupt-json!!")
            .apply()

        val store = ModelLibraryStore(prefs)
        val snap = store.reconcile(null)
        assertEquals("{corrupt-json!!", prefs.getString(ModelLibraryStore.KEY_CORRUPT_BACKUP, ""))
        assertEquals("{corrupt-json!!", prefs.getString(ModelLibraryStore.KEY_LIBRARY_JSON, ""))
        assertEquals("/safe/model.gguf", prefs.getString("model", ""))
        assertEquals("/safe/model.gguf", snap.defaultModel()?.pathOrUri)
    }

    @Test
    fun backfillMetadataEnrichesMigratedSafEntries() {
        val prefs = MutablePreferences()
        val ext = ExternalModelStore(MutablePreferences())
        ext.remember("content://ext/audio-proj.gguf", "mmproj-audio.gguf", true, emptySet())
        ext.remember("content://ext/omni-model.gguf", "omni-model.gguf", false, emptySet())

        val store = ModelLibraryStore(prefs)
        store.reconcile(ext)

        // Migrated SAF projector initially defaults to VISION and empty familyId.
        val beforeProj = store.snapshot().findProjectorByPathOrUri("content://ext/audio-proj.gguf")!!
        assertEquals(ModelLibraryStore.Modality.VISION, beforeProj.modality)
        assertEquals("", beforeProj.familyId)

        store.backfillMetadataIfMissing(
            "content://ext/omni-model.gguf",
            false,
            1_000_000L,
            GgufSelection.MetadataSummary("lfm3", "omni2b", "LFM3-Omni 2B", 2048L, false, false),
        )
        store.backfillMetadataIfMissing(
            "content://ext/audio-proj.gguf",
            true,
            200_000L,
            GgufSelection.MetadataSummary("clip", "omni2b", "LFM3-Omni 2B", 2048L, false, true),
        )

        val snap = store.snapshot()
        val afterModel = snap.findModelByPathOrUri("content://ext/omni-model.gguf")!!
        val afterProj = snap.findProjectorByPathOrUri("content://ext/audio-proj.gguf")!!
        assertEquals(ModelLibraryStore.Modality.AUDIO, afterProj.modality)
        assertEquals("omni2b", afterProj.familyId)
        assertEquals(afterProj.id, snap.resolveEffectiveProjector(afterModel)?.id)
    }

    @Test
    fun failedSafOpenForgetsNewUriAndRuntimeGuardsGeneration() {
        assertTrue(ModelImportCoordinator.shouldForgetFailedExternalUri(false, false, false))
        assertFalse(ModelImportCoordinator.shouldForgetFailedExternalUri(true, false, false))
        assertFalse(ModelImportCoordinator.shouldForgetFailedExternalUri(false, true, false))
        assertFalse(ModelImportCoordinator.shouldForgetFailedExternalUri(false, false, true))

        val ext = ExternalModelStore(MutablePreferences())
        ext.remember("content://ext/bad.gguf", "bad.gguf", false, emptySet())
        assertEquals(1, ext.list().size)
        ext.forget("content://ext/bad.gguf")
        assertTrue(ext.list().isEmpty())

        assertTrue(ModelRuntime.canSwitchModelNow(false, false, false, false))
        assertFalse(ModelRuntime.canSwitchModelNow(true, false, false, false))
        assertFalse(ModelRuntime.canSwitchModelNow(false, true, false, false))
        assertFalse(ModelRuntime.canSwitchModelNow(false, false, true, false))
        assertFalse(ModelRuntime.canSwitchModelNow(false, false, false, true))
    }

    @Test
    fun formatSizeProducesReadableMbAndGbLabels() {
        assertEquals("", ModelLibraryStore.formatSize(-1L))
        assertEquals("", ModelLibraryStore.formatSize(0L))
        assertEquals("512 MB", ModelLibraryStore.formatSize(512L * 1024L * 1024L))
        val oneAndHalfGb = (1.5 * 1024.0 * 1024.0 * 1024.0).toLong()
        assertEquals("1.50 GB", ModelLibraryStore.formatSize(oneAndHalfGb, Locale.US))
        assertEquals("1,50 GB", ModelLibraryStore.formatSize(oneAndHalfGb, Locale.forLanguageTag("pl")))
    }

    private class MutablePreferences : SharedPreferences {
        private val strings = HashMap<String, String>()
        override fun getAll(): Map<String, *> = strings
        override fun getString(key: String?, defValue: String?): String? = strings[key] ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = strings.containsKey(key)
        override fun edit(): Editor = object : Editor {
            private val pending = HashMap<String, String>(strings)
            override fun putString(key: String?, value: String?): Editor {
                if (key != null) {
                    if (value == null) pending.remove(key) else pending[key] = value
                }
                return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): Editor = this
            override fun putInt(key: String?, value: Int): Editor = this
            override fun putLong(key: String?, value: Long): Editor = this
            override fun putFloat(key: String?, value: Float): Editor = this
            override fun putBoolean(key: String?, value: Boolean): Editor = this
            override fun remove(key: String?): Editor {
                if (key != null) pending.remove(key)
                return this
            }
            override fun clear(): Editor {
                pending.clear()
                return this
            }
            override fun commit(): Boolean {
                strings.clear()
                strings.putAll(pending)
                return true
            }
            override fun apply() {
                commit()
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {}
    }
}
