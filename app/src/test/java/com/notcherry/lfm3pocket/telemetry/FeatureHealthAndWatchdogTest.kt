package com.notcherry.lfm3pocket.telemetry

import android.content.ComponentCallbacks2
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

        val (degSnap, degEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "OOM_SOFT", "retry")
        assertEquals(HealthStatus.DEGRADED, degSnap.status)
        assertFalse(degEscalated)

        val (failSnap, failEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_ERR", "crash")
        assertEquals(HealthStatus.FAILED, failSnap.status)
        assertTrue(failEscalated)

        val (_, repeatEscalated) = registry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_ERR", "crash")
        assertFalse(repeatEscalated)

        val (sttSnap, sttEscalated) = registry.recordFailure(SubsystemId.STT_ENGINE, "MODEL_MISSING")
        assertEquals(HealthStatus.FAILED, sttSnap.status)
        assertTrue(sttEscalated)
    }

    @Test
    fun trimMemoryFilterIgnoresNormalBackgroundLevels() {
        assertFalse("UI_HIDDEN (20) is normal backgrounding, not severe pressure",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse("BACKGROUND (40) must not trigger severe pressure",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse("MODERATE (60) must not trigger severe pressure",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertFalse("RUNNING_MODERATE (5) must not trigger severe pressure",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse("RUNNING_LOW (10) must not trigger severe pressure",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))

        assertTrue("RUNNING_CRITICAL (15) must trigger",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue("COMPLETE (80) must trigger",
            LocalTelemetryHub.isSevereMemoryTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun duplicateJavaCrashExitIsSuppressedWithinWindow() {
        val crashTs = 1_765_500_000_000L
        assertTrue(LocalTelemetryHub.isDuplicateJavaCrashExit("CRASH", crashTs + 2_000L, crashTs))
        assertFalse("Outside 15s window should not be suppressed",
            LocalTelemetryHub.isDuplicateJavaCrashExit("CRASH", crashTs + 30_000L, crashTs))
        assertFalse("Native crashes must never be suppressed as duplicate Java crashes",
            LocalTelemetryHub.isDuplicateJavaCrashExit("CRASH_NATIVE", crashTs + 1_000L, crashTs))
        assertFalse("ANR exits must never be suppressed",
            LocalTelemetryHub.isDuplicateJavaCrashExit("ANR", crashTs + 1_000L, crashTs))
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
            onStallDetected = { _, _ -> stallCount.incrementAndGet() },
        )

        watchdog.setForegrounded(false)
        watchdog.stepOnce()
        clock.addAndGet(10_000L)
        watchdog.stepOnce()
        assertEquals(0, stallCount.get())

        watchdog.setForegrounded(true)
        watchdog.stepOnce()
        clock.addAndGet(4_500L)
        watchdog.stepOnce()
        assertEquals(1, stallCount.get())

        clock.addAndGet(4_500L)
        watchdog.stepOnce()
        assertEquals(1, stallCount.get())

        pendingRunnable?.run()
        debugger.set(true)
        watchdog.stepOnce()
        clock.addAndGet(10_000L)
        watchdog.stepOnce()
        assertEquals(1, stallCount.get())
    }
}
