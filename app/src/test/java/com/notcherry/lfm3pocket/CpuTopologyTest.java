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

        // Scalar fphp without vector asimdhp must NOT satisfy FP16 vector arithmetic gate.
        assertFalse(CpuTopology.hasFp16("fp asimd fphp asimddp"));
        // Substring false-positives must not match whole tokens.
        assertFalse(CpuTopology.hasFp16("fp asimdhp_custom not_asimdhp"));
        assertFalse(CpuTopology.hasDotProd("fp asimddp2 mydotprod"));
        assertTrue(CpuTopology.hasDotProd("fp dotprod"));
    }

    private static List<Integer> freqs(int nHigh, int high, int nLow, int low) {
        List<Integer> out = new ArrayList<>();
        out.addAll(Collections.nCopies(nHigh, high));
        out.addAll(Collections.nCopies(nLow, low));
        return out;
    }
}
