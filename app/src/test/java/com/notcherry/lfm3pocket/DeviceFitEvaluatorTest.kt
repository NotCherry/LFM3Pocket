package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFitEvaluatorTest {
    private val roomyStorage = 10L * 1024L * 1024L * 1024L
    private val headroom = RecommendedModelManifest.STORAGE_HEADROOM_BYTES
    private val text = RecommendedModelManifest.TEXT_QAD_Q4_0
    private val omniQ4 = RecommendedModelManifest.OMNI_Q4_K_M
    private val omniQ8 = RecommendedModelManifest.OMNI_Q8_0

    @Suppress("LongParameterList")
    private fun caps(
        totalRamMb: Long = 6_144L,
        availRamMb: Long = 3_200L,
        lowMemory: Boolean = false,
        freeStorageBytes: Long = roomyStorage,
        cpuTier: CpuTier = CpuTier.ARM64_DOTPROD,
        existingPartialBytes: Long = 0L,
    ): DeviceCapabilities = DeviceCapabilities(
        totalRamMb = totalRamMb,
        availRamMb = availRamMb,
        lowMemory = lowMemory,
        freeStorageBytes = freeStorageBytes,
        cpuTier = cpuTier,
        existingPartialBytes = existingPartialBytes,
    )

    @Test
    fun ramMatrixSelectsExpectedVariantWithRoomyStorage() {
        // 2–3 GB (and 1 MB below 3,400 MB cutoff) -> blocked.
        for (ram in listOf(2_048L, 3_072L, 3_399L)) {
            val verdict = DeviceFitEvaluator.evaluate(caps(totalRamMb = ram))
            assertTrue("Expected Blocked for $ram MB, got $verdict", verdict is FitVerdict.Blocked)
            assertEquals(BlockReason.INSUFFICIENT_RAM, (verdict as FitVerdict.Blocked).reason)
        }
        // 4 GB nominal (including kernel carveout 3,400–4,999 MB) -> tight-RAM fallback to text QAD-Q4_0.
        for (ram in listOf(3_400L, 3_750L, 4_096L, 4_999L)) {
            val verdict = DeviceFitEvaluator.evaluate(caps(totalRamMb = ram))
            assertTrue("Expected TightRamFallback for $ram MB, got $verdict", verdict is FitVerdict.TightRamFallback)
            val fallback = verdict as FitVerdict.TightRamFallback
            assertEquals(text.id, fallback.variant.id)
            assertEquals(RamFallbackReason.TIGHT_TOTAL_RAM, fallback.reason)
            assertFalse(fallback.cpuSlowWarning)
        }
        // 6–8 GB nominal (5,000–10,239 MB) -> Omni Q4_K_M.
        for (ram in listOf(5_000L, 5_600L, 6_144L, 7_600L, 8_192L, 10_239L)) {
            val verdict = DeviceFitEvaluator.evaluate(caps(totalRamMb = ram))
            assertTrue("Expected Recommended for $ram MB, got $verdict", verdict is FitVerdict.Recommended)
            assertEquals(omniQ4.id, (verdict as FitVerdict.Recommended).variant.id)
        }
        // 12+ GB nominal (>= 10,240 MB) -> Omni Q8_0.
        for (ram in listOf(10_240L, 11_500L, 12_288L, 16_384L)) {
            val verdict = DeviceFitEvaluator.evaluate(caps(totalRamMb = ram))
            assertTrue("Expected Recommended for $ram MB, got $verdict", verdict is FitVerdict.Recommended)
            assertEquals(omniQ8.id, (verdict as FitVerdict.Recommended).variant.id)
        }
    }

    @Test
    fun storageBoundariesDowngradeOrBlockExactlyAtHeadroom() {
        val exactOmniQ4 = omniQ4.totalBytes + headroom
        assertTrue(
            DeviceFitEvaluator.evaluate(caps(totalRamMb = 6_144L, freeStorageBytes = exactOmniQ4))
                is FitVerdict.Recommended,
        )
        // 1 byte below Omni Q4 -> falls back to compact text model.
        val downgraded = DeviceFitEvaluator.evaluate(caps(totalRamMb = 6_144L, freeStorageBytes = exactOmniQ4 - 1L))
        assertTrue(downgraded is FitVerdict.TightStorageFallback)
        assertEquals(text.id, (downgraded as FitVerdict.TightStorageFallback).variant.id)
        assertEquals(omniQ4.id, downgraded.preferredVariant.id)

        // Exact text model size + headroom fits.
        val exactText = text.totalBytes + headroom
        assertTrue(
            DeviceFitEvaluator.evaluate(caps(totalRamMb = 6_144L, freeStorageBytes = exactText))
                is FitVerdict.TightStorageFallback,
        )
        // 1 byte below text model -> blocked.
        val blocked = DeviceFitEvaluator.evaluate(caps(totalRamMb = 6_144L, freeStorageBytes = exactText - 1L))
        assertTrue(blocked is FitVerdict.Blocked)
        assertEquals(BlockReason.INSUFFICIENT_STORAGE, (blocked as FitVerdict.Blocked).reason)

        // 4 GB phone with insufficient storage -> blocked on storage, not RAM.
        val blocked4Gb = DeviceFitEvaluator.evaluate(caps(totalRamMb = 4_096L, freeStorageBytes = exactText - 1L))
        assertEquals(BlockReason.INSUFFICIENT_STORAGE, (blocked4Gb as FitVerdict.Blocked).reason)
    }

    @Test
    fun existingPartialBytesCountTowardRequiredStorageForResume() {
        val halfOmni = omniQ4.totalBytes / 2L
        val freeAfterHalf = (omniQ4.totalBytes - halfOmni) + headroom
        val withoutPartial = DeviceFitEvaluator.evaluate(
            caps(totalRamMb = 6_144L, freeStorageBytes = freeAfterHalf, existingPartialBytes = 0L),
        )
        assertTrue(withoutPartial is FitVerdict.Blocked)
        val withPartial = DeviceFitEvaluator.evaluate(
            caps(totalRamMb = 6_144L, freeStorageBytes = freeAfterHalf, existingPartialBytes = halfOmni),
        )
        assertTrue(withPartial is FitVerdict.Recommended)
        assertEquals(omniQ4.id, (withPartial as FitVerdict.Recommended).variant.id)
    }

    @Test
    fun lowMemoryFlagOnSixGbPhoneDowngradesToCompactText() {
        val verdict = DeviceFitEvaluator.evaluate(
            caps(totalRamMb = 6_144L, availRamMb = 1_500L, lowMemory = true),
        )
        assertTrue(verdict is FitVerdict.TightRamFallback)
        assertEquals(RamFallbackReason.LOW_AVAILABLE_RAM, (verdict as FitVerdict.TightRamFallback).reason)
        assertEquals(text.id, verdict.variant.id)

        // When availRamMb is 0 (unknown), rely on totalRamMb.
        val unknownAvail = DeviceFitEvaluator.evaluate(
            caps(totalRamMb = 6_144L, availRamMb = 0L, lowMemory = true),
        )
        assertTrue(unknownAvail is FitVerdict.Recommended)
    }

    @Test
    fun cpuTierClassificationAndWarnings() {
        assertEquals(CpuTier.ARM64_I8MM, DeviceFitEvaluator.classifyCpuTier(listOf("arm64-v8a"), "asimddp i8mm"))
        assertEquals(CpuTier.ARM64_DOTPROD, DeviceFitEvaluator.classifyCpuTier(listOf("arm64-v8a"), "fp asimd asimddp"))
        assertEquals(CpuTier.ARM64_BASELINE, DeviceFitEvaluator.classifyCpuTier(listOf("arm64-v8a"), "fp asimd"))
        assertEquals(CpuTier.X86_64_EMULATOR, DeviceFitEvaluator.classifyCpuTier(listOf("x86_64"), "sse4_2 avx"))
        assertEquals(CpuTier.UNSUPPORTED, DeviceFitEvaluator.classifyCpuTier(listOf("armeabi-v7a"), "neon"))

        val unsupported = DeviceFitEvaluator.evaluate(caps(cpuTier = CpuTier.UNSUPPORTED))
        assertEquals(BlockReason.UNSUPPORTED_ARCH, (unsupported as FitVerdict.Blocked).reason)

        val baseline = DeviceFitEvaluator.evaluate(caps(cpuTier = CpuTier.ARM64_BASELINE))
        assertTrue((baseline as FitVerdict.Recommended).cpuSlowWarning)

        val i8mm = DeviceFitEvaluator.evaluate(caps(cpuTier = CpuTier.ARM64_I8MM))
        assertFalse((i8mm as FitVerdict.Recommended).cpuSlowWarning)
    }
}
