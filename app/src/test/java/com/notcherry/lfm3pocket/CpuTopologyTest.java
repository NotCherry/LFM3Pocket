package com.notcherry.lfm3pocket;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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

        String pocoX8ProMax = rmx720g + " i8mm bf16 sve sve2";
        assertTrue(CpuTopology.hasI8mm(pocoX8ProMax));
        assertFalse(CpuTopology.hasSme(pocoX8ProMax));
        assertFalse(CpuTopology.hasSme2(pocoX8ProMax));
        assertEquals("dotprod=true, fp16=true, i8mm=false, sme=false, sme2=false",
                CpuTopology.cpuIsaSummary(rmx720g));
        assertEquals("dotprod=true, fp16=true, i8mm=true, sme=false, sme2=false",
                CpuTopology.cpuIsaSummary(pocoX8ProMax));

        // Snapdragon 8 Elite Gen 5 (Oryon-3) exposes base SME without SME2.
        String sd8EliteGen5 = pocoX8ProMax + " sme smei8i32 smef16f32 smeb16f32 smef32f32";
        assertTrue(CpuTopology.hasSme(sd8EliteGen5));
        assertFalse(CpuTopology.hasSme2(sd8EliteGen5));
        assertEquals("dotprod=true, fp16=true, i8mm=true, sme=true, sme2=false",
                CpuTopology.cpuIsaSummary(sd8EliteGen5));

        // Dimensity 9500 / Arm C1-series exposes both SME and SME2.
        String dimensity9500 = sd8EliteGen5 + " sme2";
        assertTrue(CpuTopology.hasSme(dimensity9500));
        assertTrue(CpuTopology.hasSme2(dimensity9500));
        assertEquals("dotprod=true, fp16=true, i8mm=true, sme=true, sme2=true",
                CpuTopology.cpuIsaSummary(dimensity9500));

        // Scalar fphp without vector asimdhp must NOT satisfy FP16 vector arithmetic gate.
        assertFalse(CpuTopology.hasFp16("fp asimd fphp asimddp"));
        // Substring false-positives must not match whole tokens.
        assertFalse(CpuTopology.hasFp16("fp asimdhp_custom not_asimdhp"));
        assertFalse(CpuTopology.hasDotProd("fp asimddp2 mydotprod"));
        assertFalse(CpuTopology.hasI8mm("fp svei8mm i8mm2"));
        assertFalse(CpuTopology.hasSme("fp smei8i32 smef16f32 sme2"));
        assertFalse(CpuTopology.hasSme2("fp sme sme2p1"));
        assertTrue(CpuTopology.hasDotProd("fp dotprod"));

        // NativeInferenceEngine backend gate parses nativeBuildInfo() cleanly.
        assertTrue(NativeInferenceEngine.supportsPhoneNativeKernels(
                "Hanami native | arm64-v8a cpu_backend=android_armv8.6_1 (armv8.6-a+fp16+dotprod+i8mm)"));
        assertTrue(NativeInferenceEngine.supportsPhoneNativeKernels(
                "Hanami native | x86_64 cpu_backend=static"));
        assertFalse(NativeInferenceEngine.supportsPhoneNativeKernels(
                "Hanami native | cpu_backend=unavailable (dir=/data/app/; err=dlopen failed)"));
    }

    @Test public void sharedParityVectorsMatchNativeCpuTopologyHeader() throws Exception {
        List<String> lines = readSharedParityVectors();
        int checked = 0;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] cols = line.split("\t", -1);
            assertEquals("Malformed TSV line: " + line, 8, cols.length);
            String name = cols[0];
            List<CpuTopology.CpuSample> cpus = new ArrayList<>();
            for (String item : cols[1].split(",")) {
                String[] parts = item.split(":");
                assertEquals("Malformed CPU spec in " + name, 5, parts.length);
                cpus.add(new CpuTopology.CpuSample(
                        Integer.decode(parts[0]),
                        Long.decode(parts[1]),
                        Integer.decode(parts[2]),
                        Integer.decode(parts[3]),
                        Integer.decode(parts[4])));
            }
            int reqDecode = Integer.parseInt(cols[2]);
            String expKind = cols[3];
            int expRecDecode = Integer.parseInt(cols[4]);
            int expRecBatch = Integer.parseInt(cols[5]);
            String expPinDecode = cols[6];
            String expPinBatch = cols[7];

            CpuTopology.TopologyInfo info = CpuTopology.classifyTopology(cpus);
            int useDecode = reqDecode > 0 ? reqDecode : info.recommendedDecodeThreads;
            int gotBatch = CpuTopology.recommendedBatchThreads(info, useDecode, info.totalCpus);
            String gotPinDec = formatIds(CpuTopology.selectPinnedCpus(info, useDecode, false));
            String gotPinBatch = formatIds(CpuTopology.selectPinnedCpus(info, gotBatch, true));

            assertEquals(name + " kind", expKind, info.kind.name());
            assertEquals(name + " recDecode", expRecDecode, info.recommendedDecodeThreads);
            assertEquals(name + " recBatch", expRecBatch, gotBatch);
            assertEquals(name + " pinDecode", expPinDecode, gotPinDec);
            assertEquals(name + " pinBatch", expPinBatch, gotPinBatch);
            checked++;
        }
        assertTrue("Expected >= 15 shared parity vectors, got " + checked, checked >= 15);
    }

    @Test public void parseCpuListAndCpuinfoMidrsHandleHotplugGaps() {
        assertEquals(Arrays.asList(0, 1, 2, 3, 5, 7, 8),
                CpuTopology.parseCpuList("0-3,5,7-8\n", 16));
        assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5, 6, 7),
                CpuTopology.parseCpuList("0-15", 8));

        String cpuinfo = ""
                + "processor\t: 0\nCPU implementer\t: 0x51\nCPU part\t: 0x805\n\n"
                + "processor\t: 1\nCPU implementer\t: 0x51\nCPU part\t: 0x805\n\n"
                + "processor\t: 6\nCPU implementer\t: 0x51\nCPU part\t: 0x804\n\n"
                + "processor\t: 7\nCPU implementer\t: 0x51\nCPU part\t: 0x804\n\n"
                + "processor\t: 99\nCPU implementer\t: 0x41\nCPU part\t: 0xd85\n";
        Map<Integer, CpuTopology.CpuMidr> parsed = CpuTopology.parseCpuinfoMidrs(cpuinfo, 16);
        assertEquals(4, parsed.size());
        assertFalse(parsed.containsKey(2));
        assertFalse(parsed.containsKey(99));
        assertEquals(0x51, parsed.get(0).implementer);
        assertEquals(0x805, parsed.get(0).part);
        assertEquals(0x51, parsed.get(7).implementer);
        assertEquals(0x804, parsed.get(7).part);
    }

    @Test public void correctedC1AndA720aeMidrClassifications() {
        assertTrue(CpuTopology.isKnownLittleCore(0x41, 0xd8a));   // C1-Nano
        assertFalse(CpuTopology.isKnownPerfCore(0x41, 0xd8a));
        assertTrue(CpuTopology.isKnownPerfCore(0x41, 0xd89));     // Cortex-A720AE
        assertFalse(CpuTopology.isKnownLittleCore(0x41, 0xd89));
        assertTrue(CpuTopology.isKnownPerfCore(0x41, 0xd8b));     // C1-Pro
        assertTrue(CpuTopology.isKnownPerfCore(0x41, 0xd8c));     // C1-Ultra
        assertTrue(CpuTopology.isKnownPerfCore(0x41, 0xd90));     // C1-Premium
        assertTrue(CpuTopology.isKnownPerfCore(0x51, 0x002));     // Qualcomm Oryon-2 (util-linux lscpu-arm.c)
        assertFalse(CpuTopology.isKnownLittleCore(0x51, 0x002));
        assertFalse(CpuTopology.isKnownPerfCore(0x51, 0x999));    // Unallocated Qualcomm ID
        assertFalse(CpuTopology.isKnownLittleCore(0x51, 0x999));
    }

    private static List<String> readSharedParityVectors() throws Exception {
        List<String> lines = new ArrayList<>();
        InputStream stream = CpuTopologyTest.class.getResourceAsStream("/cpu_topology_parity_vectors.tsv");
        if (stream != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) lines.add(line);
            }
            return lines;
        }
        File[] candidates = new File[] {
            new File("src/test/resources/cpu_topology_parity_vectors.tsv"),
            new File("app/src/test/resources/cpu_topology_parity_vectors.tsv")
        };
        for (File f : candidates) {
            if (f.isFile()) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String line;
                    while ((line = br.readLine()) != null) lines.add(line);
                }
                return lines;
            }
        }
        throw new AssertionError("Missing cpu_topology_parity_vectors.tsv");
    }

    private static String formatIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) return "none";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    private static List<Integer> freqs(int nHigh, int high, int nLow, int low) {
        List<Integer> out = new ArrayList<>();
        out.addAll(Collections.nCopies(nHigh, high));
        out.addAll(Collections.nCopies(nLow, low));
        return out;
    }
}
