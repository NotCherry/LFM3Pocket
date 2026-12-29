package com.notcherry.lfm3pocket

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Pr3aRuntimeSafetyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun repoRoot(): Path {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return checkNotNull(dir)
    }

    private fun readSource(relative: String): String =
        repoRoot().resolve(relative).toFile().readText()

    @Test
    fun safeNativeHelpersCatchLinkageAndRuntimeThrowables() {
        val errors = listOf(
            UnsatisfiedLinkError("missing symbol"),
            NoClassDefFoundError("missing class"),
            ExceptionInInitializerError("clinit failed"),
            IllegalStateException("bad state"),
            OutOfMemoryError("oom"),
        )
        val expectedFallback = "Native build info unavailable until the library loads."
        for (error in errors) {
            val fail: () -> Nothing = { throw error }
            assertEquals(expectedFallback, safeNativeBuildInfo(fail))
            assertFalse(safeIsVulkanBuildEnabled(fail))
            assertFalse(safeIsOpenClBuildEnabled(fail))
        }
        assertEquals("ok", safeNativeBuildInfo { "ok" })
        assertTrue(safeIsVulkanBuildEnabled { true })
        assertTrue(safeIsOpenClBuildEnabled { true })
    }

    @Test
    fun reconcileVoicePackClearsStalePathAndAdoptsReadyManagedFile() {
        val missing = tempFolder.root.toPath().resolve("deleted.cact").toFile().absolutePath
        val ready = tempFolder.newFile("managed.cact").absolutePath
        val writes = mutableListOf<String>()

        val adopted = reconcileVoicePack(
            rawPath = missing,
            readyPath = ready,
            writePath = { writes.add(it) },
            checkAvailability = { SttAvailability.ready() },
            runtimeAvailable = true,
        )

        assertEquals(listOf("", ready), writes)
        assertEquals(ready, adopted.prefPath)
        assertEquals(ready, adopted.resolvedPath)
        assertTrue(adopted.hasPath)
        assertTrue(adopted.storeReady)
        assertTrue(adopted.runtimeAvailable)
        assertEquals(true, adopted.availability?.available)
    }

    @Test
    fun reconcileVoicePackClearsStalePathWhenNoManagedFileExists() {
        val missing = tempFolder.root.toPath().resolve("gone.tstt").toFile().absolutePath
        val writes = mutableListOf<String>()

        val cleared = reconcileVoicePack(
            rawPath = missing,
            readyPath = null,
            writePath = { writes.add(it) },
        )

        assertEquals(listOf(""), writes)
        assertEquals("", cleared.prefPath)
        assertFalse(cleared.hasPath)
        assertFalse(cleared.storeReady)
    }

    @Test
    fun mainActivityIsBusyIncludesBenchmarkAndStaysUnderLineLimit() {
        val main = readSource("app/src/main/java/com/notcherry/lfm3pocket/MainActivity.java")
        assertTrue("MainActivity must stay <= 600 lines", main.lines().size <= 600)
        assertTrue(main.contains("inferenceSettingsSection.isBenchmarkRunning()"))

        val inference = readSource("app/src/main/java/com/notcherry/lfm3pocket/InferenceSettingsSection.kt")
        assertTrue(inference.contains("fun isBenchmarkRunning(): Boolean = benchmarkRunning"))
        assertTrue(inference.contains("reasoningAutoButton?.isEnabled = enabled"))
        assertTrue(inference.contains("reasoningHighButton?.isEnabled = enabled"))
    }

    @Test
    fun modelImportEntryPointsGuardAgainstBusyOverlap() {
        val files = readSource("app/src/main/java/com/notcherry/lfm3pocket/ModelImportFiles.kt")
        val filesMatches = Regex("if \\(deps\\.isBusy\\.asBoolean(?:\\s*\\|\\|[^)]+)?\\) return")
            .findAll(files)
            .count()
        assertTrue("Expected >= 4 busy guards in ModelImportFiles.kt", filesMatches >= 4)

        val voice = readSource("app/src/main/java/com/notcherry/lfm3pocket/ModelImportVoiceFiles.kt")
        val voiceMatches = Regex("if \\(deps\\.isBusy\\.asBoolean\\) return")
            .findAll(voice)
            .count()
        assertEquals(3, voiceMatches)
    }

    @Test
    fun historyActivityCatchesThrowableOnAllFiveExecutorPaths() {
        val history = readSource("app/src/main/java/com/notcherry/lfm3pocket/HistoryActivity.kt")
        assertEquals(5, Regex("catch \\(failure: Throwable\\)").findAll(history).count())
        assertFalse(history.contains("catch (failure: Exception)"))
        val runSearchBody = history.substringAfter("private fun runSearchNow")
            .substringBefore("private fun refreshSearchIfActive")
        assertTrue(runSearchBody.contains("catch (failure: Throwable)"))
        assertTrue(runSearchBody.contains("searchLoading = false"))
    }

    @Test
    fun searchSettingsCatchesThrowableAndGatesAllControlsWhileBusy() {
        val search = readSource("app/src/main/java/com/notcherry/lfm3pocket/SearchSettingsSection.kt")
        assertTrue(search.contains("catch (e: Throwable)"))
        assertFalse(search.contains("catch (e: Exception)"))
        val paintBody = search.substringAfter("fun paintWebSearchControl(busy: Boolean)")
            .substringBefore("private fun currentConfig()")
        assertTrue(paintBody.contains("searchEnabledBox?.setEnabled(!busy)"))
        assertTrue(paintBody.contains("searchEndpointField?.setEnabled(!busy)"))
        assertTrue(paintBody.contains("searchApiKeyField?.setEnabled(!busy)"))
        assertTrue(paintBody.contains("providerButtons.values"))
        assertTrue(paintBody.contains("testButton?.setEnabled(!busy && !testing)"))
        assertTrue(Regex("deps\\.activityBusy\\.asBoolean").findAll(search).count() >= 4)
    }

    @Test
    fun integrationsSettingsGuardsCallbacksAndMovesFileChecksOffMainThread() {
        val src = readSource("app/src/main/java/com/notcherry/lfm3pocket/IntegrationsSettingsSection.kt")
        assertTrue(src.contains("if (host.isHostFinishing()) return@accept"))
        assertEquals(16, Regex("= uiIfAlive \\{").findAll(src).count())
        val paintSection = src.substringAfter("fun paintSpeechInputControls(")
            .substringBefore("private fun requestPackReconcile()")
        assertFalse(paintSection.contains("File(path).isFile"))
        assertFalse(paintSection.contains("setCactusWhistleModelPath"))
        assertFalse(paintSection.contains("setCactusMirageModelPath"))
        assertFalse(paintSection.contains("setTsttModelPath"))
        assertTrue(src.contains("lifecycleScope.launch(Dispatchers.IO)"))
        assertTrue(src.contains("catch (_: Throwable)"))
    }
}
