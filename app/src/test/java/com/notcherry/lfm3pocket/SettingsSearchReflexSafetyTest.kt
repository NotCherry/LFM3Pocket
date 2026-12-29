package com.notcherry.lfm3pocket

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchReflexSafetyTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    private fun twoStepTraces(count: Int): List<ReflexEvent> =
        (0 until count).flatMap { i ->
            listOf(
                ReflexEvent(
                    sessionId = "s$i",
                    tool = "fs_search",
                    arguments = mapOf("query" to "q$i", "path" to "vault"),
                    decision = ReflexDecision.APPROVED,
                    confirmRisk = false,
                    timestampMs = i * 100L,
                ),
                ReflexEvent(
                    sessionId = "s$i",
                    tool = "fs_read",
                    arguments = mapOf("path" to "vault/q$i.md"),
                    decision = ReflexDecision.APPROVED,
                    confirmRisk = false,
                    timestampMs = i * 100L + 1,
                ),
            )
        }

    @Test
    fun rolledBackReflexCanBeReinstalledWithExplicitConsent() {
        val candidate = ReflexCompiler.compile(twoStepTraces(6))!!
        val rolledBack = ReflexCompiler.rollback(candidate)
        assertEquals(ReflexState.ROLLED_BACK, rolledBack.state)

        val reinstalled = ReflexCompiler.install(rolledBack, userAccepted = true)
        assertEquals(ReflexState.INSTALLED, reinstalled.state)
        assertTrue(reinstalled.version > rolledBack.version)
    }

    @Test
    fun reflexObserverScoresShadowPolicyUsingSuffixAfterUnrelatedEvents() {
        var json = ""
        val store = ReflexStore({ json }, { json = it })
        twoStepTraces(6).forEach { store.record(it) }
        val compiled = store.refreshCandidates(nowMs = 1_000L).first()
        store.updatePolicy(ReflexCompiler.startShadow(compiled))

        var now = 2_000L
        val observer = ReflexObserver(store) {
            now += 100L
            now
        }
        repeat(5) {
            observer.observe(
                ToolRegistry.WeatherRequest(mapOf("location" to "Warsaw")),
                ReflexDecision.APPROVED,
            )
        }
        observer.observe(
            ToolRegistry.FsSearchRequest(mapOf("query" to "notes", "path" to "vault")),
            ReflexDecision.APPROVED,
        )
        observer.observe(
            ToolRegistry.FsReadRequest(
                mapOf("path" to "vault/notes.md", "start_line" to 1, "max_lines" to 20),
            ),
            ReflexDecision.APPROVED,
        )

        val updated = store.policies().first { it.id == compiled.id }
        assertEquals(1, updated.shadowAgreements)
        assertEquals(0, updated.shadowDisagreements)
    }

    @Test
    fun lanDiagnosticsServerStopShutsDownAndReportsNotRunning() {
        val server = LanDiagnosticsServer({ "# ok" }, { "" }, 0)
        val url = server.start()
        assertTrue(url.contains("token="))
        assertTrue(server.isRunning())
        server.stop()
        assertFalse(server.isRunning())
        assertEquals("", server.displayUrl())
    }

    @Test
    fun settingsSearchAndLifecycleWiringContractsHold() {
        val root = repoRoot()
        val runtimeSrc = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ModelRuntime.java")
            .toFile().readText()
        val askStart = runtimeSrc.indexOf("public void askFromNotification(")
        val askBlock = runtimeSrc.substring(askStart, runtimeSrc.indexOf("\n    }", askStart))
        assertTrue(askBlock.contains("SearchConfig.fromPreferences(preferences.raw())"))
        assertTrue(askBlock.contains("searchConfig.isReady()"))

        val mainSrc = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/MainActivity.java")
            .toFile().readText()
        assertTrue(mainSrc.contains("searchSettingsSection.dispose()"))
        assertTrue(mainSrc.lines().size <= 600)

        val builderSrc = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/MainActivityUiBuilder.kt")
            .toFile().readText()
        assertTrue(builderSrc.contains("host.imageSettingsSection?.syncFields()"))
        assertTrue(builderSrc.contains("reflexSettingsSection?.refresh()"))
        assertFalse(builderSrc.contains("\"Loading inference settings...\""))

        val devSrc = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/DeveloperModeSettingsSection.kt")
            .toFile().readText()
        assertTrue(devSrc.contains("if (activity.isFinishing || activity.isDestroyed) return@Runnable"))
        assertTrue(runtimeSrc.contains("observeReadOnly(request, result)"))
        val reflexUiSrc = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ReflexSettingsSection.kt")
            .toFile().readText()
        assertTrue(reflexUiSrc.contains("ioWorker"))
        assertTrue(reflexUiSrc.contains("lastError"))
    }

    @Test
    fun toolCoordinatorObserveReadOnlyRecordsAutoSafeAndFailed() {
        var json = ""
        val store = ReflexStore({ json }, { json = it })
        val coordinator = ToolCoordinator(
            ToolCoordinator.Handler { AndroidActionExecutor.ActionResult(true, "OK", "ok") },
            ToolCoordinator.PermissionPolicy.fromPredicate { true },
        ) { 1000L }
        coordinator.reflexObserver = ReflexObserver(store) { 1000L }

        coordinator.observeReadOnly(
            ToolRegistry.CalculatorRequest(mapOf("expression" to "2+2")),
            AndroidActionExecutor.ActionResult(true, "OK", "4"),
        )
        coordinator.observeReadOnly(
            ToolRegistry.FsReadRequest(mapOf("path" to "missing.md", "start_line" to 1, "max_lines" to 20)),
            AndroidActionExecutor.ActionResult(false, "NOT_FOUND", "missing"),
        )

        val events = store.events()
        assertEquals(2, events.size)
        assertEquals(ReflexDecision.AUTO_SAFE, events[0].decision)
        assertEquals(ReflexDecision.FAILED, events[1].decision)
    }
}
