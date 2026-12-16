package com.notcherry.lfm3pocket

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization tests for the pure decision predicates extracted from
 * ModelRuntime into [ModelRuntimeDecisions] (Kotlin-first batch 60).
 * Expectations pin the original Java behaviour, including threshold
 * boundaries, the trim debounce quirks, and Java `isBlank()` semantics.
 */
class ModelRuntimeDecisionsTest {
    // shouldPrewarmSystemPrompt

    @Test
    fun prewarmRequiresToolModeAndNoLowMemory() {
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, false, 100_000L, 0L))
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(true, 4096L, true, 100_000L, 0L))
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 100_000L, 0L))
    }

    @Test
    fun prewarmRamThresholdIs2560MbInclusive() {
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 2559L, true, 100_000L, 0L))
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 2560L, true, 100_000L, 0L))
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 0L, true, 100_000L, 0L))
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, -1L, true, 100_000L, 0L))
    }

    @Test
    fun prewarmSkipsWithin60sAfterTrim() {
        // lastKvReleaseMs = 50_000; window is [0, 60_000) ms after it.
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 50_000L, 50_000L))
        assertFalse(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 109_999L, 50_000L))
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 110_000L, 50_000L))
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 200_000L, 50_000L))
    }

    @Test
    fun prewarmIgnoresUnsetOrFutureTrimTimestamp() {
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 100_000L, 0L))
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 100_000L, -5L))
        // Clock skew: now before the recorded release is not "within 60 s".
        assertTrue(ModelRuntimeDecisions.shouldPrewarmSystemPrompt(false, 4096L, true, 49_999L, 50_000L))
    }

    // shouldPersistModelPath

    @Test
    fun persistRejectsNullEmptyAndFdPaths() {
        assertFalse(ModelRuntimeDecisions.shouldPersistModelPath(null))
        assertFalse(ModelRuntimeDecisions.shouldPersistModelPath(""))
        assertFalse(ModelRuntimeDecisions.shouldPersistModelPath("/proc/self/fd/74"))
        assertFalse(ModelRuntimeDecisions.shouldPersistModelPath("/proc/self/fd/"))
    }

    @Test
    fun persistAcceptsRealPathsAndUris() {
        assertTrue(ModelRuntimeDecisions.shouldPersistModelPath("/storage/emulated/0/models/a.gguf"))
        assertTrue(ModelRuntimeDecisions.shouldPersistModelPath("content://com.android.providers/1"))
        // Prefix check is exact: no trailing slash or different case still persists.
        assertTrue(ModelRuntimeDecisions.shouldPersistModelPath("/proc/self/fd"))
        assertTrue(ModelRuntimeDecisions.shouldPersistModelPath("/PROC/self/fd/74"))
        assertTrue(ModelRuntimeDecisions.shouldPersistModelPath(" "))
    }

    // canSwitchModelNow

    @Test
    fun canSwitchOnlyWhenFullyIdle() {
        assertTrue(ModelRuntimeDecisions.canSwitchModelNow(false, false, false, false))
        assertFalse(ModelRuntimeDecisions.canSwitchModelNow(true, false, false, false))
        assertFalse(ModelRuntimeDecisions.canSwitchModelNow(false, true, false, false))
        assertFalse(ModelRuntimeDecisions.canSwitchModelNow(false, false, true, false))
        assertFalse(ModelRuntimeDecisions.canSwitchModelNow(false, false, false, true))
        assertFalse(ModelRuntimeDecisions.canSwitchModelNow(true, true, true, true))
    }

    // shouldApplyRestore

    @Test
    fun restoreAppliesOnlyForSameIdAndEpochs() {
        assertTrue(ModelRuntimeDecisions.shouldApplyRestore("conv-1", "conv-1", 3, 3, 1, 1))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("conv-old", "conv-new", 3, 3, 1, 1))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("conv-1", "conv-1", 3, 4, 1, 1))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("conv-1", "conv-1", 3, 3, 1, 2))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("conv-1", null, 3, 3, 1, 1))
        assertTrue(ModelRuntimeDecisions.shouldApplyRestore(" conv-1 ", " conv-1 ", 0, 0, 0, 0))
    }

    @Test
    fun restoreRejectsBlankRequestedIdWithJavaSemantics() {
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore(null, "conv-1", 3, 3, 1, 1))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("", "", 3, 3, 1, 1))
        assertFalse(ModelRuntimeDecisions.shouldApplyRestore("  \t\n", "  \t\n", 3, 3, 1, 1))
        // Java String.isBlank() uses Character.isWhitespace: NBSP is not blank.
        assertTrue(ModelRuntimeDecisions.shouldApplyRestore("\u00A0", "\u00A0", 3, 3, 1, 1))
    }

    // shouldReleaseKvForTrim

    @Test
    fun releaseKvOnlyOnCriticalOrModerateAndAbove() {
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun releaseKvLevelBoundaries() {
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(-1))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(0))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(14))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(15))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(16))
        assertFalse(ModelRuntimeDecisions.shouldReleaseKvForTrim(59))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(60))
        assertTrue(ModelRuntimeDecisions.shouldReleaseKvForTrim(100))
    }

    // shouldEscalateTrimToUnload

    @Test
    fun escalateNeverBelowCriticalOrComplete() {
        // MODERATE (60) sheds KV but never escalates, even without keepLoaded.
        assertFalse(escalate(level = 60, keepLoaded = false))
        assertFalse(escalate(level = 20, keepLoaded = false))
        assertFalse(escalate(level = 79, keepLoaded = false))
        assertFalse(escalate(level = 0, keepLoaded = false, systemLowMemory = true))
    }

    @Test
    fun escalateImmediatelyWhenNotKeepLoadedOrLowMemory() {
        assertTrue(escalate(level = 15, keepLoaded = false))
        assertTrue(escalate(level = 80, keepLoaded = false))
        assertTrue(escalate(level = 15, keepLoaded = true, systemLowMemory = true))
        assertTrue(escalate(level = 80, keepLoaded = true, systemLowMemory = true))
    }

    @Test
    fun escalateCompleteKeepLoadedNeedsFgsAnd512Mb() {
        assertFalse(escalate(level = 80, keepLoaded = true, fgsActive = true, availRamMb = 512L))
        assertFalse(escalate(level = 100, keepLoaded = true, fgsActive = true, availRamMb = 4096L))
        assertTrue(escalate(level = 80, keepLoaded = true, fgsActive = true, availRamMb = 511L))
        assertTrue(escalate(level = 80, keepLoaded = true, fgsActive = false, availRamMb = 4096L))
    }

    @Test
    fun escalateCriticalKeepLoadedFirstTrimOnlyShedsKv() {
        assertFalse(escalate(level = 15, keepLoaded = true, nowMs = 100_000L, lastKvReleaseMs = 0L))
        assertFalse(escalate(level = 15, keepLoaded = true, nowMs = 100_000L, lastKvReleaseMs = -1L))
    }

    @Test
    fun escalateCriticalKeepLoadedDebouncesDuplicateBursts() {
        // Repeat within [0, 3_000) ms with >= 512 MB free is a duplicate burst.
        assertFalse(
            escalate(level = 15, keepLoaded = true, availRamMb = 512L, nowMs = 50_000L, lastKvReleaseMs = 50_000L),
        )
        assertFalse(
            escalate(level = 15, keepLoaded = true, availRamMb = 4096L, nowMs = 52_999L, lastKvReleaseMs = 50_000L),
        )
        // At 3_000 ms the repeat is real pressure and escalates.
        assertTrue(
            escalate(level = 15, keepLoaded = true, availRamMb = 4096L, nowMs = 53_000L, lastKvReleaseMs = 50_000L),
        )
        // Low headroom skips the debounce even inside the window.
        assertTrue(
            escalate(level = 15, keepLoaded = true, availRamMb = 511L, nowMs = 51_000L, lastKvReleaseMs = 50_000L),
        )
    }

    @Test
    fun escalateCriticalKeepLoadedWindowEndsAfter60s() {
        assertTrue(escalate(level = 15, keepLoaded = true, nowMs = 110_000L, lastKvReleaseMs = 50_000L))
        assertFalse(escalate(level = 15, keepLoaded = true, nowMs = 110_001L, lastKvReleaseMs = 50_000L))
        assertFalse(escalate(level = 15, keepLoaded = true, nowMs = 500_000L, lastKvReleaseMs = 50_000L))
    }

    @Test
    fun escalateCriticalKeepLoadedClockSkewQuirk() {
        // now before the recorded release: debounce needs since >= 0, so it
        // falls through to since <= 60_000 and escalates. Pinned verbatim.
        assertTrue(
            escalate(level = 15, keepLoaded = true, availRamMb = 4096L, nowMs = 49_999L, lastKvReleaseMs = 50_000L),
        )
    }

    // ModelRuntime delegates keep the original signatures wired to the above.

    @Test
    fun modelRuntimeDelegatesMatchDecisions() {
        assertTrue(ModelRuntime.shouldPrewarmSystemPrompt(false, 4096L, true, 100_000L, 0L))
        assertFalse(ModelRuntime.shouldPersistModelPath("/proc/self/fd/74"))
        assertTrue(ModelRuntime.canSwitchModelNow(false, false, false, false))
        assertTrue(ModelRuntime.shouldApplyRestore("conv-1", "conv-1", 3, 3, 1, 1))
        assertTrue(ModelRuntime.shouldReleaseKvForTrim(15))
        assertTrue(ModelRuntime.shouldEscalateTrimToUnload(80, false, false, false, 0L, 0L, 0L))
    }

    @Suppress("LongParameterList") // Mirrors the predicate signature.
    private fun escalate(
        level: Int,
        keepLoaded: Boolean,
        fgsActive: Boolean = false,
        systemLowMemory: Boolean = false,
        availRamMb: Long = 4096L,
        nowMs: Long = 100_000L,
        lastKvReleaseMs: Long = 0L,
    ): Boolean =
        ModelRuntimeDecisions.shouldEscalateTrimToUnload(
            level,
            keepLoaded,
            fgsActive,
            systemLowMemory,
            availRamMb,
            nowMs,
            lastKvReleaseMs,
        )
}
