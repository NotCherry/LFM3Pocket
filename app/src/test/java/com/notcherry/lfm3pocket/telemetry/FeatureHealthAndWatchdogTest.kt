package com.notcherry.lfm3pocket.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class FeatureHealthAndWatchdogTest {

    @Test
    fun healthRegistryTracksTransitionsAndEscalatesOnRepeatedFailure() {
        val clock = AtomicLong(1_000L)
        val registry = FeatureHealthRegistry(clock::get)

        assertEquals(SubsystemId.entries.size, registry.snapshotAll().size)

        val okSnap = registry.recordSuccess(SubsystemId.LLM_RUNTIME, latencyMs = 320L, backend = "vulkan")
        assertEquals(HealthStatus.HEALTHY, okSnap.status)
        assertEquals("vulkan", okSnap.activeBackend)

        // Single failure after prior success -> DEGRADED (not yet FAILED)
        val (degSnap, degEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "OOM_SOFT", "retry")
        assertEquals(HealthStatus.DEGRADED, degSnap.status)
        assertFalse(degEscalated)

        // Second consecutive failure -> FAILED + escalates once
        val (failSnap, failEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_ERR", "crash")
        assertEquals(HealthStatus.FAILED, failSnap.status)
        assertTrue(failEscalated)

        // Third consecutive failure -> still FAILED, does not re-escalate
        val (_, repeatEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_ERR", "crash")
        assertFalse(repeatEscalated)

        // Failure with no prior success -> immediately FAILED + escalates
        val (sttSnap, sttEscalated) = registry.recordFailure(SubsystemId.STT_ENGINE, "MODEL_MISSING")
        assertEquals(HealthStatus.FAILED, sttSnap.status)
        assertTrue(sttEscalated)

        assertTrue(registry.summaryLine().contains("2 failed"))
    }

    @Test
    fun breadcrumbStoreCapsEntriesAndPersistsAcrossReload() {
        val dir = Files.createTempDirectory("hanami-bc-test").toFile()
        try {
            val file = File(dir, BreadcrumbStore.FILE_NAME)
            val clock = AtomicLong(5_000L)
            val store = BreadcrumbStore(storageFile = file, ioExecutor = null, clockMs = clock::get, maxEntries = 10)
            for (i in 1..15) {
                clock.addAndGet(100L)
                store.record("APP", "STEP_$i", "Bearer secretTokenValue$i")
            }
            assertEquals(10, store.snapshot().size)
            assertEquals("STEP_6", store.snapshot().first().action)
            assertEquals("STEP_15", store.snapshot().last().action)
            assertFalse(store.snapshot().last().detail.contains("secretTokenValue15"))

            // Reload from disk simulating post-SIGSEGV restart
            val reloaded = BreadcrumbStore(storageFile = file, ioExecutor = null, maxEntries = 10)
            assertEquals(10, reloaded.snapshot().size)
            assertEquals("STEP_15", reloaded.snapshot().last().action)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun softAnrWatchdogDetectsForegroundStallOnceAndSkipsWhenDebuggerAttached() {
        val clock = AtomicLong(10_000L)
        val debugger = AtomicBoolean(false)
        val stallCount = AtomicInteger(0)
        val lastStallMs = AtomicLong(0L)
        var pendingRunnable: Runnable? = null

        val watchdog = SoftAnrWatchdog(
            stallThresholdMs = 4_000L,
            postToMain = { r ->
                pendingRunnable = r
                true
            },
            mainThreadStackSupplier = { "main thread state=BLOCKED\n  at Fake.block(Fake.java:1)\n" },
            isDebuggerAttached = { debugger.get() },
            clockMs = clock::get,
            onStallDetected = { ms, _ ->
                stallCount.incrementAndGet()
                lastStallMs.set(ms)
            },
        )

        // Backgrounded -> no stall reported
        watchdog.setForegrounded(false)
        watchdog.stepOnce()
        clock.addAndGet(10_000L)
        watchdog.stepOnce()
        assertEquals(0, stallCount.get())

        // Foregrounded -> posts heartbeat, then stalls 4.5s -> reports once
        watchdog.setForegrounded(true)
        watchdog.stepOnce()
        clock.addAndGet(4_500L)
        watchdog.stepOnce()
        assertEquals(1, stallCount.get())
        assertEquals(4_500L, lastStallMs.get())

        // Still stalled -> does not duplicate alert
        clock.addAndGet(4_500L)
        watchdog.stepOnce()
        assertEquals(1, stallCount.get())

        // Main thread recovers and processes heartbeat
        pendingRunnable?.run()
        debugger.set(true)
        watchdog.stepOnce()
        clock.addAndGet(10_000L)
        watchdog.stepOnce()
        assertEquals("Debugger attached must suppress soft-ANR alerts", 1, stallCount.get())
    }
}
