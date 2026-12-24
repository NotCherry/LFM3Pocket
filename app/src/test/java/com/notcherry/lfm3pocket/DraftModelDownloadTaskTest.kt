package com.notcherry.lfm3pocket

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/** JVM unit tests for [DraftModelDownloadTask], [DraftModelStore], and [ModelDownloadManager.startDraftModel]. */
class DraftModelDownloadTaskTest {
    @After
    fun tearDown() {
        ModelDownloadCoordinator.resetForTests()
        ModelDownloadManager.resetInstanceForTests()
        DraftModelDownloadTask.resetForTests()
    }

    @Test
    fun downloadSuccessPersistsSelectionAttachesAndConsumesCompletionOnce() {
        val filesDir = Files.createTempDirectory("draft-ok").toFile()
        val prefs = ModelDownloadManagerContractTest.MutablePreferences()
        val context = fakeContext(filesDir, prefs)
        val runtimePrefs = RuntimePreferences(context)
        val attached = AtomicReference<File>()
        val store = DraftModelStore(
            modelsDir = File(filesDir, DraftModelStore.MODELS_DIR_NAME),
            draftsDir = File(filesDir, DraftModelStore.DRAFTS_RELATIVE_DIR),
            runtimePrefs = runtimePrefs,
            attachRuntime = { attached.set(it) },
        )
        val preset = DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M
        val task = DraftModelDownloadTask(
            store = store,
            presetProvider = { preset },
            fetch = { spec, progress, _, _ ->
                spec.target.parentFile?.mkdirs()
                spec.target.writeBytes("fake-gguf-payload".toByteArray())
                progress?.onFile(spec.displayName, 17L, spec.totalFallbackBytes)
            },
        )

        val result = ModelDownloadCoordinator.run(task, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.SUCCESS, result)

        val expectedTarget = store.modelFile(preset)
        assertTrue(expectedTarget.isFile)
        assertFalse(store.partialFile(preset).exists())
        assertEquals(expectedTarget.absolutePath, runtimePrefs.draftModelPath())
        assertEquals(preset.displayName, runtimePrefs.draftModelName())
        assertEquals(expectedTarget, attached.get())

        val completed = DraftModelDownloadTask.consumeCompletedFile()
        assertEquals(expectedTarget, completed)
        assertNull(DraftModelDownloadTask.consumeCompletedFile())
        assertEquals(DraftDownloadState.Idle, DraftModelDownloadTask.state.value)
    }

    @Test
    fun shaMismatchRejectsDownloadAndPreservesExistingDraft() {
        val filesDir = Files.createTempDirectory("draft-sha").toFile()
        val prefs = ModelDownloadManagerContractTest.MutablePreferences()
        val context = fakeContext(filesDir, prefs)
        val runtimePrefs = RuntimePreferences(context)
        val draftsDir = File(filesDir, DraftModelStore.DRAFTS_RELATIVE_DIR).apply { mkdirs() }
        val existingDraft = File(draftsDir, "existing.gguf").apply { writeText("keep-me") }
        runtimePrefs.setDraftModel(existingDraft.absolutePath, "Existing Draft")

        val store = DraftModelStore(
            modelsDir = File(filesDir, DraftModelStore.MODELS_DIR_NAME),
            draftsDir = draftsDir,
            runtimePrefs = runtimePrefs,
        )
        val preset = DraftModelManifest.Preset.LFM3_1_7B_DSPARK_Q4_0
        val task = DraftModelDownloadTask(
            store = store,
            presetProvider = { preset },
            fetch = { spec, _, _, _ ->
                spec.target.parentFile?.mkdirs()
                spec.target.writeText("corrupt")
                spec.target.delete()
                throw PackShaMismatchException("SHA-256 mismatch")
            },
        )

        val result = ModelDownloadCoordinator.run(task, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.FAILED, result)
        assertTrue(existingDraft.isFile)
        assertEquals(existingDraft.absolutePath, runtimePrefs.draftModelPath())
        assertFalse(store.modelFile(preset).exists())
        assertFalse(store.partialFile(preset).exists())

        val error = DraftModelDownloadTask.consumeError()
        assertNotNull(error)
        assertTrue(error!!.contains("SHA-256 mismatch"))
        assertNull(DraftModelDownloadTask.consumeError())
        assertEquals(DraftDownloadState.Idle, DraftModelDownloadTask.state.value)
    }

    @Test
    fun userCancelDiscardsPartialAndResetsStateToIdle() {
        val filesDir = Files.createTempDirectory("draft-cancel").toFile()
        val prefs = ModelDownloadManagerContractTest.MutablePreferences()
        val context = fakeContext(filesDir, prefs)
        val store = DraftModelStore(
            modelsDir = File(filesDir, DraftModelStore.MODELS_DIR_NAME),
            draftsDir = File(filesDir, DraftModelStore.DRAFTS_RELATIVE_DIR),
            runtimePrefs = RuntimePreferences(context),
        )
        val preset = DraftModelManifest.Preset.LFM3_VL_2B_DFLASH2_Q4_K_M
        val task = DraftModelDownloadTask(
            store = store,
            presetProvider = { preset },
            fetch = { spec, _, _, cancel ->
                spec.target.parentFile?.mkdirs()
                spec.target.writeText("partial-data")
                cancel?.requestUserCancel()
                cancel?.throwIfCancelled()
            },
        )

        val result = ModelDownloadCoordinator.run(task, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.CANCELLED, result)
        assertFalse(store.partialFile(preset).exists())
        assertFalse(store.modelFile(preset).exists())
        assertNull(DraftModelDownloadTask.consumeError())
        assertEquals(DraftDownloadState.Idle, DraftModelDownloadTask.state.value)
    }

    @Test
    fun backgroundCompletionDeletesReplacedManagedDraftAndKeepsUnmanagedFiles() {
        val filesDir = Files.createTempDirectory("draft-replace").toFile()
        val prefs = ModelDownloadManagerContractTest.MutablePreferences()
        val context = fakeContext(filesDir, prefs)
        val runtimePrefs = RuntimePreferences(context)
        val modelsDir = File(filesDir, DraftModelStore.MODELS_DIR_NAME).apply { mkdirs() }
        val draftsDir = File(filesDir, DraftModelStore.DRAFTS_RELATIVE_DIR).apply { mkdirs() }
        val oldPreset = DraftModelManifest.Preset.LFM3_1_7B_DSPARK_Q4_0
        val oldDraft = File(draftsDir, oldPreset.fileName).apply { writeText("old-draft") }
        runtimePrefs.setDraftModel(oldDraft.absolutePath, oldPreset.displayName)

        val store = DraftModelStore(modelsDir, draftsDir, runtimePrefs)
        val newPreset = DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M
        val task = DraftModelDownloadTask(
            store = store,
            presetProvider = { newPreset },
            fetch = { spec, _, _, _ ->
                spec.target.writeText("new-draft")
            },
        )

        val result = ModelDownloadCoordinator.run(task, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.SUCCESS, result)
        assertFalse("Old managed draft should be cleaned up", oldDraft.exists())
        assertTrue(store.modelFile(newPreset).isFile)

        // Verify deleteManagedDraftFile cleans up files in models/drafts and leaves unmanaged files untouched.
        val externalDir = Files.createTempDirectory("draft-external").toFile()
        val externalFile = File(externalDir, "user-file.gguf").apply { writeText("keep") }
        DraftModelStore.deleteManagedDraftFile(filesDir, externalFile.absolutePath)
        assertTrue(externalFile.isFile)
        DraftModelStore.deleteManagedDraftFile(filesDir, store.modelFile(newPreset).absolutePath)
        assertFalse(store.modelFile(newPreset).exists())
    }

    @Test
    fun startDraftModelRejectsWhenAnotherDownloadIsQueuedWithoutOverwritingPresetId() {
        val filesDir = Files.createTempDirectory("draft-guard").toFile()
        val prefs = ModelDownloadManagerContractTest.MutablePreferences()
        val context = fakeContext(filesDir, prefs)
        val runtimePrefs = RuntimePreferences(context)
        runtimePrefs.setPendingDraftPresetId(DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M.id)

        val manager = ModelDownloadManager(
            context = context,
            usableSpace = ModelDownloadPolicies.UsableSpace { 10L * 1024L * 1024L * 1024L },
            meteredNetwork = ModelDownloadPolicies.MeteredNetwork { false },
        )
        ModelDownloadCoordinator.markQueued(ModelDownloadKind.CACTUS_WHISTLE)

        val outcome = manager.startDraftModel(
            DraftModelManifest.Preset.LFM3_VL_2B_DSPARK_Q4_0,
            meteredConfirmed = true,
        )
        assertEquals(ModelDownloadManager.StartResult.ALREADY_RUNNING, outcome)
        assertEquals(
            DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M.id,
            runtimePrefs.pendingDraftPresetId(),
        )
    }

    private fun fakeContext(
        filesDir: File,
        preferences: SharedPreferences,
    ): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesDir

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
    }
}
