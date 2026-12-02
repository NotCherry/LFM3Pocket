package com.notcherry.lfm3pocket;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;

public class CpuTopologyTest {
    @Test public void rmx2170TwoClusterUsesOnlyBigCores() {
        // 2×A76 @ 2.3 GHz + 6×A55 @ 1.8 GHz → only the high cluster (2).
        List<Integer> freqs = freqs(2, 2300000, 6, 1800000);
        assertEquals(2, CpuTopology.recommendedDecodeThreads(freqs, 8));
        assertEquals(2, CpuTopology.threadsFromFrequencyClusters(freqs));
    }

    @Test public void threeClusterIncludesBigAndMid() {
        // 1×prime + 3×mid + 4×little
        List<Integer> freqs = new ArrayList<>();
        freqs.add(3000000);
        freqs.addAll(Collections.nCopies(3, 2400000));
        freqs.addAll(Collections.nCopies(4, 1800000));
        assertEquals(4, CpuTopology.recommendedDecodeThreads(freqs, 8));
    }

    @Test public void fourPlusFourTwoClusterUsesOnlyHighest() {
        List<Integer> freqs = freqs(4, 2800000, 4, 1800000);
        assertEquals(4, CpuTopology.recommendedDecodeThreads(freqs, 8));
    }

    @Test public void eightHomogeneousUsesAllCapped() {
        List<Integer> freqs = Collections.nCopies(8, 2000000);
        // One distinct frequency → treat as homogeneous (no "second" cluster).
        assertEquals(8, CpuTopology.threadsFromFrequencyClusters(freqs));
        assertEquals(8, CpuTopology.recommendedDecodeThreads(freqs, 8));
    }

    @Test public void missingSysfsUsesPocketPalEightyPercent() {
        assertEquals(4, CpuTopology.recommendedDecodeThreads(Collections.emptyList(), 4));
        assertEquals(6, CpuTopology.recommendedDecodeThreads(Collections.emptyList(), 8));
        assertEquals(1, CpuTopology.recommendedDecodeThreads(null, 1));
    }

    @Test public void clampHonoursLogicalAndSoftCap() {
        assertEquals(1, CpuTopology.clampThreads(0, 8));
        assertEquals(8, CpuTopology.clampThreads(99, 8));
        assertEquals(4, CpuTopology.clampThreads(8, 4));
    }

    @Test public void liveRecommendedStaysWithinSoftCap() {
        int threads = CpuTopology.recommendedDecodeThreads();
        assertTrue(threads >= CpuTopology.MIN_THREADS);
        assertTrue(threads <= CpuTopology.MAX_THREADS);
        assertTrue(threads <= CpuTopology.logicalProcessors());
    }

    @Test public void batchThreadsScalePrefillWithoutBreakingSingleThreadMode() {
        // Without sysfs topology (homogeneous/unknown fallback): 8 cores scale to 6.
        assertEquals(6, CpuTopology.recommendedBatchThreads(2, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(4, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(6, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(8, 8));
        // Explicit single-thread decode stays single-threaded for prefill too.
        assertEquals(1, CpuTopology.recommendedBatchThreads(1, 8));
        // Smaller CPUs clamp cleanly to logical cores.
        assertEquals(4, CpuTopology.recommendedBatchThreads(2, 4));
        assertEquals(2, CpuTopology.recommendedBatchThreads(2, 2));
        assertEquals(1, CpuTopology.recommendedBatchThreads(4, 1));
    }

    @Test public void twoClusterBigLittleBatchThreadsAvoidSlowLittleBarrierStalls() {
        // RMX2170 (2×A76 @ 2.3 GHz + 6×A55 @ 1.8 GHz): keep prefill on big cluster (2) by default,
        // while honoring higher explicit user thread choices.
        List<Integer> rmx = freqs(2, 2300000, 6, 1800000);
        assertEquals(2, CpuTopology.recommendedBatchThreads(rmx, 2, 8));
        assertEquals(4, CpuTopology.recommendedBatchThreads(rmx, 4, 8));
        assertEquals(1, CpuTopology.recommendedBatchThreads(rmx, 1, 8));

        // 4+4 two-cluster (fastCores > 2) preserves ADR 0001 §4's wider 80%/max-6 prefill pool.
        List<Integer> fourPlusFour = freqs(4, 2800000, 4, 1800000);
        assertEquals(6, CpuTopology.recommendedBatchThreads(fourPlusFour, 4, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(fourPlusFour, 2, 8));

        // 3-cluster (1×prime + 3×mid + 4×little) and homogeneous keep the 80%-of-cores rule (6).
        List<Integer> threeCluster = new ArrayList<>();
        threeCluster.add(3000000);
        threeCluster.addAll(Collections.nCopies(3, 2400000));
        threeCluster.addAll(Collections.nCopies(4, 1800000));
        assertEquals(6, CpuTopology.recommendedBatchThreads(threeCluster, 4, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(Collections.nCopies(8, 2000000), 2, 8));
    }

    @Test public void cpuFeatureChecksRequireExactTokensAndVectorFp16() {
        String rmx720g = "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp";
        assertTrue(CpuTopology.hasDotProd(rmx720g));
        assertTrue(CpuTopology.hasFp16(rmx720g));
        assertFalse(CpuTopology.hasI8mm(rmx720g));

        String dimensity9500s = rmx720g + " i8mm sve2 bf16";
        assertTrue(CpuTopology.hasI8mm(dimensity9500s));
        assertFalse(CpuTopology.hasI8mm("fp asimd svei8mm i8mm2"));

        // Scalar fphp without vector asimdhp must NOT satisfy FP16 vector arithmetic gate.
        assertFalse(CpuTopology.hasFp16("fp asimd fphp asimddp"));
        // Substring false-positives must not match whole tokens.
        assertFalse(CpuTopology.hasFp16("fp asimdhp_custom not_asimdhp"));
        assertFalse(CpuTopology.hasDotProd("fp asimddp2 mydotprod"));
        assertTrue(CpuTopology.hasDotProd("fp dotprod"));
    }

    @Test public void pocoX8ProMaxDimensity9500sUsesAllBigCorePrefill() {
        // POCO X8 Pro Max (MT6991Z): 4×A720 @ 2.40 GHz + 3×X4 @ 3.30 GHz + 1×X925 @ 3.73 GHz.
        List<Integer> freqs = Arrays.asList(
                2400000, 2400000, 2400000, 2400000,
                3300000, 3300000, 3300000, 3730000);
        List<Integer> caps = Arrays.asList(620, 620, 620, 620, 900, 900, 900, 1024);
        List<CpuTopology.CpuMidr> midrs = Arrays.asList(
                midr(0x41, 0xd81), midr(0x41, 0xd81), midr(0x41, 0xd81), midr(0x41, 0xd81),
                midr(0x41, 0xd82), midr(0x41, 0xd82), midr(0x41, 0xd82), midr(0x41, 0xd85));

        // Tier A (MIDR): decode pins to 4 X-cores, prefill uses all 8 big cores.
        CpuTopology.TopologyInfo infoMidr = CpuTopology.classifyTopology(8, freqs, null, midrs);
        assertEquals(CpuTopology.TopologyKind.ALL_BIG, infoMidr.kind);
        assertEquals(4, CpuTopology.recommendedDecodeThreads(freqs, null, midrs, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(freqs, null, midrs, 4, 8));
        assertEquals(1, CpuTopology.recommendedBatchThreads(freqs, null, midrs, 1, 8));

        // Tier B (cpu_capacity without MIDR): identical result.
        CpuTopology.TopologyInfo infoCap = CpuTopology.classifyTopology(8, freqs, caps, null);
        assertEquals(CpuTopology.TopologyKind.ALL_BIG, infoCap.kind);
        assertEquals(4, CpuTopology.recommendedDecodeThreads(freqs, caps, null, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(freqs, caps, null, 4, 8));
    }

    @Test public void snapdragon8EliteOryonIsNotThrottledToTwoThreads() {
        // Snapdragon 8 Elite: 6×Oryon-Perf @ 3.53 GHz + 2×Oryon-Prime @ 4.32 GHz (2 clusters, NO little cores).
        List<Integer> freqs = Arrays.asList(
                3530000, 3530000, 3530000, 3530000, 3530000, 3530000,
                4320000, 4320000);
        List<Integer> caps = Arrays.asList(820, 820, 820, 820, 820, 820, 1024, 1024);
        List<CpuTopology.CpuMidr> midrs = Collections.nCopies(8, midr(0x51, 0x001));

        // Tier A (MIDR): must NOT fall into RMX2170's 2-thread big.LITTLE cap.
        assertEquals(CpuTopology.TopologyKind.ALL_BIG,
                CpuTopology.classifyTopology(8, freqs, null, midrs).kind);
        assertEquals(6, CpuTopology.recommendedDecodeThreads(freqs, null, midrs, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(freqs, null, midrs, 6, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(freqs, null, midrs, 2, 8));

        // Tier B (cpu_capacity): identical All-Big-Core behavior.
        assertEquals(CpuTopology.TopologyKind.ALL_BIG,
                CpuTopology.classifyTopology(8, freqs, caps, null).kind);
        assertEquals(6, CpuTopology.recommendedDecodeThreads(freqs, caps, null, 8));
        assertEquals(8, CpuTopology.recommendedBatchThreads(freqs, caps, null, 6, 8));
    }

    @Test public void exynos2400AndSnapdragon8Gen3FourClusterKeepAllSixBigMidCores() {
        // Exynos 2400 (10 cores, 4 clusters): 4×A520 + 3×A720@2.6 + 2×A720@2.9 + 1×X4@3.2.
        List<Integer> exynosFreqs = Arrays.asList(
                1950000, 1950000, 1950000, 1950000,
                2600000, 2600000, 2600000,
                2900000, 2900000,
                3200000);
        List<Integer> exynosCaps = Arrays.asList(320, 320, 320, 320, 650, 650, 650, 760, 760, 1024);
        List<CpuTopology.CpuMidr> exynosMidrs = Arrays.asList(
                midr(0x41, 0xd80), midr(0x41, 0xd80), midr(0x41, 0xd80), midr(0x41, 0xd80),
                midr(0x41, 0xd81), midr(0x41, 0xd81), midr(0x41, 0xd81),
                midr(0x41, 0xd81), midr(0x41, 0xd81),
                midr(0x41, 0xd82));

        CpuTopology.TopologyInfo exInfo = CpuTopology.classifyTopology(10, exynosFreqs, exynosCaps, exynosMidrs);
        assertEquals(CpuTopology.TopologyKind.MIXED, exInfo.kind);
        assertEquals(6, exInfo.fastCores);
        assertEquals(6, CpuTopology.recommendedDecodeThreads(exynosFreqs, exynosCaps, exynosMidrs, 10));
        assertEquals(6, CpuTopology.recommendedBatchThreads(exynosFreqs, exynosCaps, exynosMidrs, 6, 10));

        // Snapdragon 8 Gen 3 (8 cores, 4 clusters): 2×A520 + 2×A720@2.96 + 3×A720@3.15 + 1×X4@3.30.
        List<Integer> sd8g3Freqs = Arrays.asList(
                2270000, 2270000, 2960000, 2960000, 3150000, 3150000, 3150000, 3300000);
        List<CpuTopology.CpuMidr> sd8g3Midrs = Arrays.asList(
                midr(0x41, 0xd80), midr(0x41, 0xd80),
                midr(0x41, 0xd81), midr(0x41, 0xd81),
                midr(0x41, 0xd81), midr(0x41, 0xd81), midr(0x41, 0xd81),
                midr(0x41, 0xd82));
        assertEquals(6, CpuTopology.recommendedDecodeThreads(sd8g3Freqs, null, sd8g3Midrs, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(sd8g3Freqs, null, sd8g3Midrs, 6, 8));
    }

    @Test public void rmx2170WithKryoMidrAndCapacityPreservesTwoThreadCap() {
        // RMX2170 Snapdragon 720G: 6×Kryo-465-Silver (0x51/0x805) + 2×Kryo-465-Gold (0x51/0x804).
        List<Integer> freqs = Arrays.asList(
                1804800, 1804800, 1804800, 1804800, 1804800, 1804800,
                2323200, 2323200);
        List<Integer> caps = Arrays.asList(380, 380, 380, 380, 380, 380, 1024, 1024);
        List<CpuTopology.CpuMidr> midrs = Arrays.asList(
                midr(0x51, 0x805), midr(0x51, 0x805), midr(0x51, 0x805),
                midr(0x51, 0x805), midr(0x51, 0x805), midr(0x51, 0x805),
                midr(0x51, 0x804), midr(0x51, 0x804));

        assertEquals(2, CpuTopology.recommendedDecodeThreads(freqs, caps, midrs, 8));
        assertEquals(2, CpuTopology.recommendedBatchThreads(freqs, caps, midrs, 2, 8));
        assertEquals(4, CpuTopology.recommendedBatchThreads(freqs, caps, midrs, 4, 8));
        assertEquals(2, CpuTopology.recommendedBatchThreads(freqs, caps, null, 2, 8));
    }

    @Test public void uniformEightLittleCoresFallsBackSafely() {
        // Older Nokia / budget 8×Cortex-A53: all cores are known little → uniform fallback, never 0.
        List<Integer> freqs = Collections.nCopies(8, 1800000);
        List<CpuTopology.CpuMidr> midrs = Collections.nCopies(8, midr(0x41, 0xd03));
        assertEquals(CpuTopology.TopologyKind.UNIFORM,
                CpuTopology.classifyTopology(8, freqs, null, midrs).kind);
        assertEquals(6, CpuTopology.recommendedDecodeThreads(freqs, null, midrs, 8));
        assertEquals(6, CpuTopology.recommendedBatchThreads(freqs, null, midrs, 6, 8));
    }

    @Test public void parseCpuinfoMidrsHandlesRealProcCpuinfo() {
        String sample = ""
                + "processor\t: 0\n"
                + "CPU implementer\t: 0x41\n"
                + "CPU part\t: 0xd81\n\n"
                + "processor\t: 1\n"
                + "CPU implementer\t: 0x41\n"
                + "CPU part\t: 0xd85\n\n"
                + "processor\t: 99\n"
                + "CPU implementer\t: 0x51\n"
                + "CPU part\t: 0x001\n";
        List<CpuTopology.CpuMidr> parsed = CpuTopology.parseCpuinfoMidrs(sample, 2);
        assertEquals(2, parsed.size());
        assertEquals(0x41, parsed.get(0).implementer);
        assertEquals(0xd81, parsed.get(0).part);
        assertEquals(0x41, parsed.get(1).implementer);
        assertEquals(0xd85, parsed.get(1).part);
    }

    private static CpuTopology.CpuMidr midr(int implementer, int part) {
        return new CpuTopology.CpuMidr(implementer, part);
    }

    private static List<Integer> freqs(int nHigh, int high, int nLow, int low) {
        List<Integer> out = new ArrayList<>();
        out.addAll(Collections.nCopies(nHigh, high));
        out.addAll(Collections.nCopies(nLow, low));
        return out;
    }
}
