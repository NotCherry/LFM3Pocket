package com.notcherry.lfm3pocket;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Detects decode and batched-prefill thread defaults from SoC CPU topology.
 *
 * <p>Uses a three-tier classifier kept in exact sync with {@code app/src/main/cpp/cpu_topology.h}:
 * <ol>
 *   <li>Per-CPU ARM/Qualcomm MIDR ({@code CPU implementer} + {@code CPU part} from
 *       {@code /proc/cpuinfo}) to distinguish true little cores (A53/A55/A510/A520/Kryo Silver)
 *       from performance/big cores (Cortex-A7x/X/C1, Qualcomm Oryon/Kryo Gold).</li>
 *   <li>Linux EAS {@code cpu_capacity} ({@code 0..1024}, Android 10+) where cores below 50% of
 *       max capacity are classified as little cores.</li>
 *   <li>Frequency-cluster fallback ({@code cpuinfo_max_freq}) when neither MIDR nor capacity is
 *       available.</li>
 * </ol>
 */
public final class CpuTopology {
    public static final int MAX_THREADS = 8;
    public static final int MIN_THREADS = 1;

    enum TopologyKind {
        UNIFORM,
        MIXED,
        ALL_BIG
    }

    static final class CpuMidr {
        final int implementer;
        final int part;

        CpuMidr(int implementer, int part) {
            this.implementer = implementer;
            this.part = part;
        }

        boolean isValid() {
            return implementer >= 0 && part >= 0;
        }
    }

    static final class TopologyInfo {
        final TopologyKind kind;
        final int fastCores;
        final int recommendedDecodeThreads;
        final boolean isTwoCluster;

        TopologyInfo(TopologyKind kind, int fastCores, int recommendedDecodeThreads, boolean isTwoCluster) {
            this.kind = kind;
            this.fastCores = fastCores;
            this.recommendedDecodeThreads = recommendedDecodeThreads;
            this.isTwoCluster = isTwoCluster;
        }
    }

    private CpuTopology() {}

    public static int logicalProcessors() {
        return Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /** Recommended decode threads from live sysfs + /proc/cpuinfo (or PocketPal fallback). */
    public static int recommendedDecodeThreads() {
        int hw = logicalProcessors();
        return recommendedDecodeThreads(
                readMaxFrequencies(hw), readCpuCapacities(hw), readCpuMidrs(hw), hw);
    }

    /**
     * Pure frequency-only policy retained for existing unit tests.
     * {@code freqs} is one max-frequency (kHz) per logical CPU; empty means sysfs unavailable.
     */
    public static int recommendedDecodeThreads(List<Integer> freqs, int logicalProcessors) {
        int logical = Math.max(1, logicalProcessors);
        int recommended;
        if (freqs == null || freqs.size() < 2) {
            recommended = pocketPalThreads(logical);
        } else {
            recommended = threadsFromFrequencyClusters(freqs);
            if (recommended < 1) recommended = pocketPalThreads(logical);
        }
        return clampThreads(recommended, logical);
    }

    /** Full three-tier pure policy matching native {@code classify_topology}. */
    static int recommendedDecodeThreads(List<Integer> freqs,
                                        List<Integer> capacities,
                                        List<CpuMidr> midrs,
                                        int logicalProcessors) {
        int logical = Math.max(1, logicalProcessors);
        TopologyInfo info = classifyTopology(logical, freqs, capacities, midrs);
        return clampThreads(info.recommendedDecodeThreads, logical);
    }

    static TopologyInfo classifyTopology(int logicalProcessors,
                                         List<Integer> freqs,
                                         List<Integer> capacities,
                                         List<CpuMidr> midrs) {
        int n = Math.max(1, logicalProcessors);
        int defaultDecode = clampThreads(pocketPalThreads(n), n);

        Map<Integer, Integer> byFreq = new LinkedHashMap<>();
        List<Integer> sortedUniqueFreqs = new ArrayList<>();
        if (freqs != null) {
            int limit = Math.min(n, freqs.size());
            for (int i = 0; i < limit; i++) {
                Integer f = freqs.get(i);
                if (f != null && f > 0) {
                    if (!byFreq.containsKey(f)) sortedUniqueFreqs.add(f);
                    byFreq.put(f, byFreq.getOrDefault(f, 0) + 1);
                }
            }
        }
        Collections.sort(sortedUniqueFreqs);

        // Tier A: ARM/Qualcomm MIDR per logical CPU.
        if (midrs != null && midrs.size() >= n) {
            int validCount = 0;
            int perfCount = 0;
            int littleCount = 0;
            int nonLittleCount = 0;
            for (int i = 0; i < n; i++) {
                CpuMidr m = midrs.get(i);
                if (m == null || !m.isValid()) continue;
                validCount++;
                if (isKnownLittleCore(m.implementer, m.part)) {
                    littleCount++;
                } else {
                    nonLittleCount++;
                    if (isKnownPerfCore(m.implementer, m.part)) {
                        perfCount++;
                    }
                }
            }
            if (validCount == n && (perfCount > 0 || littleCount > 0)) {
                if (littleCount > 0 && nonLittleCount > 0) {
                    return new TopologyInfo(
                            TopologyKind.MIXED,
                            nonLittleCount,
                            clampThreads(nonLittleCount, n),
                            sortedUniqueFreqs.size() == 2);
                }
                if (littleCount == 0 && perfCount == n) {
                    return buildAllBigInfo(n, byFreq, sortedUniqueFreqs);
                }
            }
        }

        // Tier B: Linux EAS cpu_capacity (0..1024, Android 10+).
        if (capacities != null && capacities.size() >= n) {
            int validCaps = 0;
            int maxCap = 0;
            int minCap = 0;
            for (int i = 0; i < n; i++) {
                Integer c = capacities.get(i);
                if (c != null && c > 0) {
                    validCaps++;
                    if (maxCap == 0 || c > maxCap) maxCap = c;
                    if (minCap == 0 || c < minCap) minCap = c;
                }
            }
            if (validCaps == n && maxCap > 0) {
                int perfCount = 0;
                for (int i = 0; i < n; i++) {
                    if (capacities.get(i) * 2 >= maxCap) {
                        perfCount++;
                    }
                }
                if (perfCount > 0 && perfCount < n) {
                    return new TopologyInfo(
                            TopologyKind.MIXED,
                            perfCount,
                            clampThreads(perfCount, n),
                            sortedUniqueFreqs.size() == 2);
                }
                if (perfCount == n && (sortedUniqueFreqs.size() >= 2 || minCap < maxCap)) {
                    return buildAllBigInfo(n, byFreq, sortedUniqueFreqs);
                }
            }
        }

        // Tier C: Frequency-cluster fallback.
        if (sortedUniqueFreqs.size() >= 2) {
            int highest = sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 1);
            int fast = byFreq.get(highest);
            if (sortedUniqueFreqs.size() >= 3) {
                int mid = sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 2);
                fast += byFreq.get(mid);
            }
            return new TopologyInfo(
                    TopologyKind.MIXED,
                    fast,
                    clampThreads(fast, n),
                    sortedUniqueFreqs.size() == 2);
        }

        return new TopologyInfo(TopologyKind.UNIFORM, 0, defaultDecode, false);
    }

    private static TopologyInfo buildAllBigInfo(int n,
                                                Map<Integer, Integer> byFreq,
                                                List<Integer> sortedUniqueFreqs) {
        int decode;
        if (sortedUniqueFreqs.size() >= 3) {
            int top1 = sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 1);
            int top2 = sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 2);
            decode = clampThreads(byFreq.get(top1) + byFreq.get(top2), n);
        } else {
            decode = clampThreads(pocketPalThreads(n), n);
        }
        return new TopologyInfo(TopologyKind.ALL_BIG, n, decode, false);
    }

    static boolean isKnownLittleCore(int implementer, int part) {
        if (implementer == 0x41) {
            switch (part) {
                case 0xd03: // Cortex-A53
                case 0xd05: // Cortex-A55
                case 0xd46: // Cortex-A510
                case 0xd80: // Cortex-A520
                case 0xd88: // Cortex-A520AE
                case 0xd89: // Arm C1-Nano
                    return true;
                default:
                    return false;
            }
        }
        if (implementer == 0x51) {
            switch (part) {
                case 0x801: // Kryo 2xx Silver
                case 0x803: // Kryo 385 Silver
                case 0x805: // Kryo 4xx Silver (Snapdragon 720G / RMX2170)
                    return true;
                default:
                    return false;
            }
        }
        return false;
    }

    static boolean isKnownPerfCore(int implementer, int part) {
        if (implementer == 0x41) {
            switch (part) {
                case 0xd07: // Cortex-A57
                case 0xd08: // Cortex-A72
                case 0xd09: // Cortex-A73
                case 0xd0a: // Cortex-A75
                case 0xd0b: // Cortex-A76
                case 0xd0d: // Cortex-A77
                case 0xd41: // Cortex-A78
                case 0xd44: // Cortex-X1
                case 0xd47: // Cortex-A710
                case 0xd48: // Cortex-X2
                case 0xd4d: // Cortex-A715
                case 0xd4e: // Cortex-X3
                case 0xd81: // Cortex-A720
                case 0xd82: // Cortex-X4
                case 0xd85: // Cortex-X925
                case 0xd87: // Cortex-A725
                case 0xd8b: // Arm C1-Pro
                case 0xd8c: // Arm C1-Premium
                case 0xd8e: // Arm C1-Ultra
                    return true;
                default:
                    return false;
            }
        }
        if (implementer == 0x51) {
            switch (part) {
                case 0x001: // Qualcomm Oryon (Snapdragon 8 Elite)
                case 0x002: // Qualcomm Oryon Gen 3 (Snapdragon 8 Elite Gen 5)
                case 0x800: // Kryo 2xx Gold
                case 0x802: // Kryo 385 Gold
                case 0x804: // Kryo 4xx Gold (Snapdragon 720G / RMX2170)
                    return true;
                default:
                    return false;
            }
        }
        if (implementer == 0x53) {
            return part >= 0x001 && part <= 0x004;
        }
        return false;
    }

    /**
     * Count cores in the highest cluster; include the second-highest only when
     * there are >= 3 distinct frequency clusters (big+mid+little).
     */
    static int threadsFromFrequencyClusters(List<Integer> freqs) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        List<Integer> sortedUnique = new ArrayList<>();
        for (int f : freqs) {
            if (!counts.containsKey(f)) sortedUnique.add(f);
            counts.put(f, counts.getOrDefault(f, 0) + 1);
        }
        if (sortedUnique.isEmpty()) return 0;
        Collections.sort(sortedUnique);
        int highest = sortedUnique.get(sortedUnique.size() - 1);
        int threads = counts.get(highest);
        if (sortedUnique.size() >= 3) {
            int mid = sortedUnique.get(sortedUnique.size() - 2);
            threads += counts.get(mid);
        }
        return threads;
    }

    /** PocketPal deviceCapabilities.getRecommendedThreadCount */
    static int pocketPalThreads(int logical) {
        return logical <= 4 ? logical : Math.max(1, (int) Math.floor(logical * 0.8));
    }

    public static int clampThreads(int threads) {
        return clampThreads(threads, logicalProcessors());
    }

    public static int clampThreads(int threads, int logicalProcessors) {
        int logical = Math.max(1, logicalProcessors);
        int capped = Math.min(threads, Math.min(MAX_THREADS, logical));
        return Math.max(MIN_THREADS, capped);
    }

    /** Recommended batched prefill threads matching native {@code choose_batch_threads}. */
    public static int recommendedBatchThreads(int decodeThreads) {
        int hw = logicalProcessors();
        return recommendedBatchThreads(
                readMaxFrequencies(hw), readCpuCapacities(hw), readCpuMidrs(hw), decodeThreads, hw);
    }

    /** Pure policy for unit tests matching native {@code choose_batch_threads} without sysfs topology. */
    public static int recommendedBatchThreads(int decodeThreads, int logicalProcessors) {
        return recommendedBatchThreads(null, null, null, decodeThreads, logicalProcessors);
    }

    /** Pure frequency-only overload retained for existing unit tests. */
    public static int recommendedBatchThreads(List<Integer> freqs, int decodeThreads, int logicalProcessors) {
        return recommendedBatchThreads(freqs, null, null, decodeThreads, logicalProcessors);
    }

    /**
     * Full topology-aware batch thread policy matching native {@code choose_batch_threads} in
     * {@code cpu_topology.h} (keep both implementations in sync).
     */
    static int recommendedBatchThreads(List<Integer> freqs,
                                       List<Integer> capacities,
                                       List<CpuMidr> midrs,
                                       int decodeThreads,
                                       int logicalProcessors) {
        int hw = Math.max(1, logicalProcessors);
        int clampedDecode = Math.max(MIN_THREADS, Math.min(decodeThreads, hw));
        if (clampedDecode <= 1) return 1;

        TopologyInfo topo = classifyTopology(hw, freqs, capacities, midrs);
        if (topo.kind == TopologyKind.ALL_BIG) {
            int target = Math.min(MAX_THREADS, hw);
            return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, target), hw));
        }
        if (topo.kind == TopologyKind.MIXED && topo.fastCores > 0) {
            if (topo.isTwoCluster && topo.fastCores <= 2 && topo.fastCores < hw) {
                return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, topo.fastCores), hw));
            }
            if (topo.fastCores >= 6 && topo.fastCores < hw) {
                int target = Math.min(MAX_THREADS, topo.fastCores);
                return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, target), hw));
            }
        }
        int recommended = hw <= 4 ? hw : Math.min(6, Math.max(1, (hw * 4) / 5));
        return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, recommended), hw));
    }

    public static String cpuFeatures() {
        StringBuilder features = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String lower = line.trim().toLowerCase(Locale.ROOT);
                if (lower.startsWith("features") || lower.startsWith("flags")) {
                    int idx = lower.indexOf(':');
                    if (idx >= 0 && idx + 1 < lower.length()) {
                        features.append(lower.substring(idx + 1).trim()).append(' ');
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return features.toString().trim();
    }

    static boolean hasFeatureToken(String features, String token) {
        if (features == null || token == null || token.isEmpty()) return false;
        String target = token.toLowerCase(Locale.ROOT);
        for (String part : features.toLowerCase(Locale.ROOT).split("\\s+")) {
            if (target.equals(part)) return true;
        }
        return false;
    }

    public static boolean hasDotProd() {
        return hasDotProd(cpuFeatures());
    }

    static boolean hasDotProd(String features) {
        return hasFeatureToken(features, "asimddp") || hasFeatureToken(features, "dotprod");
    }

    /**
     * Checks for ARMv8.2-A vector FP16 arithmetic ({@code asimdhp}), required by ggml's
     * {@code __ARM_FEATURE_FP16_VECTOR_ARITHMETIC} kernels ({@code fmla v0.8h}). Scalar
     * {@code fphp} alone is intentionally excluded.
     */
    public static boolean hasFp16() {
        return hasFp16(cpuFeatures());
    }

    static boolean hasFp16(String features) {
        return hasFeatureToken(features, "asimdhp");
    }

    public static boolean hasI8mm() {
        return hasI8mm(cpuFeatures());
    }

    static boolean hasI8mm(String features) {
        return hasFeatureToken(features, "i8mm");
    }

    static List<CpuMidr> parseCpuinfoMidrs(String content, int logicalProcessors) {
        int cap = Math.max(0, logicalProcessors);
        int[] impls = new int[cap];
        int[] parts = new int[cap];
        for (int i = 0; i < cap; i++) {
            impls[i] = -1;
            parts[i] = -1;
        }
        if (content != null && !content.isEmpty()) {
            int currentCpu = -1;
            for (String line : content.split("\n")) {
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if ("processor".equals(key)) {
                    int idx = parseIntSafe(val);
                    currentCpu = (idx >= 0 && idx < cap) ? idx : -1;
                } else if (currentCpu >= 0) {
                    if ("cpu implementer".equals(key)) {
                        int parsed = parseIntSafe(val);
                        if (parsed >= 0) impls[currentCpu] = parsed;
                    } else if ("cpu part".equals(key)) {
                        int parsed = parseIntSafe(val);
                        if (parsed >= 0) parts[currentCpu] = parsed;
                    }
                }
            }
        }
        List<CpuMidr> out = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            out.add(new CpuMidr(impls[i], parts[i]));
        }
        return out;
    }

    private static int parseIntSafe(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        try {
            return Integer.decode(raw);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static List<Integer> readMaxFrequencies() {
        return readMaxFrequencies(logicalProcessors());
    }

    private static List<Integer> readMaxFrequencies(int logical) {
        return readPerCpuSysfsInt(logical, "cpufreq/cpuinfo_max_freq");
    }

    private static List<Integer> readCpuCapacities(int logical) {
        return readPerCpuSysfsInt(logical, "cpu_capacity");
    }

    private static List<Integer> readPerCpuSysfsInt(int logical, String relativePath) {
        int cap = Math.max(0, logical);
        List<Integer> out = new ArrayList<>(cap);
        File cpuRoot = new File("/sys/devices/system/cpu");
        for (int i = 0; i < cap; i++) {
            File f = new File(cpuRoot, "cpu" + i + "/" + relativePath);
            int val = 0;
            if (f.isFile()) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String line = br.readLine();
                    if (line != null) {
                        int parsed = Integer.parseInt(line.trim());
                        if (parsed > 0) val = parsed;
                    }
                } catch (Exception ignored) {
                }
            }
            out.add(val);
        }
        return out;
    }

    private static List<CpuMidr> readCpuMidrs(int logical) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return parseCpuinfoMidrs(sb.toString(), logical);
    }
}
