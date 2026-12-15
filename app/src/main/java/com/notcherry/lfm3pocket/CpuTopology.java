package com.notcherry.lfm3pocket;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Detects decode and batched-prefill thread defaults from SoC CPU topology.
 *
 * <p>Uses a three-tier classifier kept in exact sync with {@code app/src/main/cpp/cpu_topology.h}
 * (verified by shared parity test vectors in {@code cpu_topology_parity_vectors.tsv}):
 * <ol>
 *   <li>Per-CPU ARM/Qualcomm/HiSilicon/Samsung MIDR ({@code CPU implementer} + {@code CPU part}
 *       from {@code /proc/cpuinfo}) over real {@code /sys/devices/system/cpu/possible} CPU IDs,
 *       tolerating hotplugged/offline cores.</li>
 *   <li>Linux EAS {@code cpu_capacity} ({@code 0..1024}, Android 10+) where cores below 50% of
 *       max capacity are classified as little cores.</li>
 *   <li>Frequency-cluster fallback ({@code cpuinfo_max_freq}) when neither MIDR nor capacity is
 *       available.</li>
 * </ol>
 */
public final class CpuTopology {
    public static final int MAX_THREADS = 8;
    public static final int MIN_THREADS = 1;
    private static final int MAX_SCAN_CPUS = 128;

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

    static final class CpuSample {
        final int cpuId;
        final long maxFreqKhz;
        final int capacity;
        final int implementer;
        final int part;

        CpuSample(int cpuId, long maxFreqKhz, int capacity, int implementer, int part) {
            this.cpuId = cpuId;
            this.maxFreqKhz = maxFreqKhz;
            this.capacity = capacity;
            this.implementer = implementer;
            this.part = part;
        }

        boolean hasMidr() {
            return implementer >= 0 && part >= 0;
        }
    }

    static final class TopologyInfo {
        final TopologyKind kind;
        final List<Integer> decodeCpus;
        final List<Integer> prefillCpus;
        final int totalCpus;
        final int recommendedDecodeThreads;
        final boolean hasConfirmedLittle;
        final boolean isTwoCluster;

        TopologyInfo(TopologyKind kind,
                     List<Integer> decodeCpus,
                     List<Integer> prefillCpus,
                     int totalCpus,
                     int recommendedDecodeThreads,
                     boolean hasConfirmedLittle,
                     boolean isTwoCluster) {
            this.kind = kind;
            this.decodeCpus = Collections.unmodifiableList(new ArrayList<>(decodeCpus));
            this.prefillCpus = Collections.unmodifiableList(new ArrayList<>(prefillCpus));
            this.totalCpus = Math.max(1, totalCpus);
            this.recommendedDecodeThreads = recommendedDecodeThreads;
            this.hasConfirmedLittle = hasConfirmedLittle;
            this.isTwoCluster = isTwoCluster;
        }
    }

    private static final class CachedLiveTopology {
        static final TopologyInfo INSTANCE = detectLiveTopology();
    }

    private CpuTopology() {}

    public static int logicalProcessors() {
        return Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /** Recommended decode threads from cached live sysfs + /proc/cpuinfo (or PocketPal fallback). */
    public static int recommendedDecodeThreads() {
        TopologyInfo live = CachedLiveTopology.INSTANCE;
        return clampThreads(live.recommendedDecodeThreads,
                Math.min(live.totalCpus, logicalProcessors()));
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
    static TopologyInfo classifyTopology(List<CpuSample> rawCpus) {
        List<CpuSample> cpus = new ArrayList<>();
        if (rawCpus != null) {
            for (CpuSample s : rawCpus) {
                if (s != null && s.cpuId >= 0) cpus.add(s);
            }
        }
        int n = Math.max(1, cpus.size());
        int defaultDecode = clampThreads(pocketPalThreads(n), n);
        if (cpus.isEmpty()) {
            return new TopologyInfo(
                    TopologyKind.UNIFORM,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    n,
                    defaultDecode,
                    false,
                    false);
        }

        Map<Long, List<Integer>> byFreq = new LinkedHashMap<>();
        List<Long> sortedUniqueFreqs = new ArrayList<>();
        for (int i = 0; i < cpus.size(); i++) {
            long f = cpus.get(i).maxFreqKhz;
            if (f > 0) {
                if (!byFreq.containsKey(f)) {
                    sortedUniqueFreqs.add(f);
                    byFreq.put(f, new ArrayList<>());
                }
                byFreq.get(f).add(i);
            }
        }
        Collections.sort(sortedUniqueFreqs);

        // Tier A: ARM/Qualcomm/HiSilicon/Samsung MIDR per CPU (tolerates offline CPU gaps).
        int validMidrs = 0;
        int perfMidrs = 0;
        int littleMidrs = 0;
        Map<Long, Integer> freqClass = new HashMap<>();
        Map<Integer, Integer> capClass = new HashMap<>();
        for (CpuSample c : cpus) {
            if (!c.hasMidr()) continue;
            validMidrs++;
            if (isKnownLittleCore(c.implementer, c.part)) {
                littleMidrs++;
                recordHint(freqClass, c.maxFreqKhz, -1);
                recordHint(capClass, c.capacity, -1);
            } else {
                if (isKnownPerfCore(c.implementer, c.part)) {
                    perfMidrs++;
                }
                recordHint(freqClass, c.maxFreqKhz, 1);
                recordHint(capClass, c.capacity, 1);
            }
        }
        boolean hasUnrecognizedMidrs = validMidrs > 0 && perfMidrs == 0 && littleMidrs == 0;
        if (validMidrs > 0 && (perfMidrs > 0 || littleMidrs > 0)) {
            List<Integer> nonLittleIdxs = new ArrayList<>();
            int totalLittle = 0;
            for (int i = 0; i < cpus.size(); i++) {
                CpuSample c = cpus.get(i);
                if (c.hasMidr()) {
                    if (isKnownLittleCore(c.implementer, c.part)) {
                        totalLittle++;
                    } else {
                        nonLittleIdxs.add(i);
                    }
                } else {
                    int inferred = 0;
                    if (c.maxFreqKhz > 0 && freqClass.containsKey(c.maxFreqKhz)) {
                        inferred = freqClass.get(c.maxFreqKhz);
                    }
                    if (inferred == 0 && c.capacity > 0 && capClass.containsKey(c.capacity)) {
                        inferred = capClass.get(c.capacity);
                    }
                    if (inferred < 0) totalLittle++;
                    else if (inferred > 0) nonLittleIdxs.add(i);
                }
            }
            if (totalLittle > 0 && !nonLittleIdxs.isEmpty()) {
                return buildMixedInfo(cpus, nonLittleIdxs, n, sortedUniqueFreqs.size() == 2, true);
            }
            if (totalLittle == 0 && perfMidrs == validMidrs) {
                return buildAllBigInfo(cpus, n, byFreq, sortedUniqueFreqs);
            }
        }

        // Tier B: Linux EAS cpu_capacity (0..1024, Android 10+).
        int validCaps = 0;
        int maxCap = 0;
        int minCap = 0;
        for (CpuSample c : cpus) {
            if (c.capacity > 0) {
                validCaps++;
                if (maxCap == 0 || c.capacity > maxCap) maxCap = c.capacity;
                if (minCap == 0 || c.capacity < minCap) minCap = c.capacity;
            }
        }
        if (validCaps >= 2 && maxCap > 0) {
            List<Integer> perfIdxs = new ArrayList<>();
            int littleCaps = 0;
            for (int i = 0; i < cpus.size(); i++) {
                int cap = cpus.get(i).capacity;
                if (cap <= 0) continue;
                if (cap * 2 >= maxCap) perfIdxs.add(i);
                else littleCaps++;
            }
            if (littleCaps > 0 && !perfIdxs.isEmpty()) {
                return buildMixedInfo(cpus, perfIdxs, n, sortedUniqueFreqs.size() == 2, true);
            }
            if (littleCaps == 0 && perfIdxs.size() == validCaps
                    && (sortedUniqueFreqs.size() >= 2 || minCap < maxCap)) {
                return buildAllBigInfo(cpus, n, byFreq, sortedUniqueFreqs);
            }
        }

        // Tier C: Frequency-cluster fallback when MIDR and cpu_capacity are unavailable.
        // Skip narrowing when MIDRs were readable but unrecognized (e.g. a future SoC) so a
        // 2+6 all-big CPU without cpu_capacity falls back to UNIFORM (80%/max-6) rather than 2/2.
        if (!hasUnrecognizedMidrs && sortedUniqueFreqs.size() >= 2) {
            List<Integer> fastIdxs = new ArrayList<>();
            fastIdxs.addAll(byFreq.get(sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 1)));
            if (sortedUniqueFreqs.size() >= 3) {
                fastIdxs.addAll(byFreq.get(sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 2)));
            }
            return buildMixedInfo(cpus, fastIdxs, n, sortedUniqueFreqs.size() == 2, false);
        }

        return new TopologyInfo(
                TopologyKind.UNIFORM,
                Collections.emptyList(),
                Collections.emptyList(),
                n,
                defaultDecode,
                false,
                false);
    }

    private static <K extends Number> void recordHint(Map<K, Integer> map, K key, int cls) {
        if (key.longValue() <= 0) return;
        Integer existing = map.get(key);
        if (existing == null) map.put(key, cls);
        else if (existing != cls) map.put(key, 0);
    }

    private static List<Integer> toCpuIdsDescPerf(List<CpuSample> cpus, List<Integer> idxs) {
        List<Integer> copy = new ArrayList<>(idxs);
        copy.sort((a, b) -> {
            CpuSample ca = cpus.get(a);
            CpuSample cb = cpus.get(b);
            if (ca.capacity != cb.capacity) return Integer.compare(cb.capacity, ca.capacity);
            if (ca.maxFreqKhz != cb.maxFreqKhz) return Long.compare(cb.maxFreqKhz, ca.maxFreqKhz);
            return Integer.compare(cb.cpuId, ca.cpuId);
        });
        List<Integer> ids = new ArrayList<>(copy.size());
        for (int idx : copy) ids.add(cpus.get(idx).cpuId);
        return ids;
    }

    private static TopologyInfo buildAllBigInfo(List<CpuSample> cpus,
                                                int n,
                                                Map<Long, List<Integer>> byFreq,
                                                List<Long> sortedUniqueFreqs) {
        List<Integer> allIdxs = new ArrayList<>(cpus.size());
        for (int i = 0; i < cpus.size(); i++) allIdxs.add(i);
        List<Integer> prefillIds = toCpuIdsDescPerf(cpus, allIdxs);
        List<Integer> decodeIds;
        int decodeThreads;
        if (sortedUniqueFreqs.size() >= 3) {
            List<Integer> topIdxs = new ArrayList<>();
            topIdxs.addAll(byFreq.get(sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 1)));
            topIdxs.addAll(byFreq.get(sortedUniqueFreqs.get(sortedUniqueFreqs.size() - 2)));
            decodeIds = toCpuIdsDescPerf(cpus, topIdxs);
            decodeThreads = clampThreads(decodeIds.size(), n);
        } else {
            decodeIds = prefillIds;
            decodeThreads = clampThreads(pocketPalThreads(n), n);
        }
        return new TopologyInfo(TopologyKind.ALL_BIG, decodeIds, prefillIds, n, decodeThreads, false, false);
    }

    private static TopologyInfo buildMixedInfo(List<CpuSample> cpus,
                                               List<Integer> perfIdxs,
                                               int n,
                                               boolean isTwoCluster,
                                               boolean confirmedLittle) {
        List<Integer> perfIds = toCpuIdsDescPerf(cpus, perfIdxs);
        return new TopologyInfo(
                TopologyKind.MIXED,
                perfIds,
                perfIds,
                n,
                clampThreads(perfIds.size(), n),
                confirmedLittle,
                isTwoCluster);
    }

    // Verified against Linux arch/arm64/include/asm/cputype.h and util-linux lscpu-arm.c.
    static boolean isKnownLittleCore(int implementer, int part) {
        if (implementer == 0x41) {
            switch (part) {
                case 0xd01: // Cortex-A32
                case 0xd02: // Cortex-A34
                case 0xd03: // Cortex-A53
                case 0xd04: // Cortex-A35
                case 0xd05: // Cortex-A55
                case 0xd46: // Cortex-A510
                case 0xd80: // Cortex-A520
                case 0xd88: // Cortex-A520AE
                case 0xd8a: // Arm C1-Nano
                case 0xd8f: // Cortex-A320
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
                case 0xd42: // Cortex-A78AE
                case 0xd44: // Cortex-X1
                case 0xd47: // Cortex-A710
                case 0xd48: // Cortex-X2
                case 0xd4b: // Cortex-A78C
                case 0xd4c: // Cortex-X1C
                case 0xd4d: // Cortex-A715
                case 0xd4e: // Cortex-X3
                case 0xd81: // Cortex-A720
                case 0xd82: // Cortex-X4
                case 0xd85: // Cortex-X925
                case 0xd87: // Cortex-A725
                case 0xd89: // Cortex-A720AE
                case 0xd8b: // Arm C1-Pro
                case 0xd8c: // Arm C1-Ultra
                case 0xd90: // Arm C1-Premium
                    return true;
                default:
                    return false;
            }
        }
        if (implementer == 0x51) {
            switch (part) {
                case 0x001: // Qualcomm Oryon (Snapdragon 8 Elite)
                case 0x002: // Qualcomm Oryon-2 (util-linux lscpu-arm.c)
                case 0x201: // Kryo (1st-gen)
                case 0x205: // Kryo (1st-gen)
                case 0x211: // Kryo (1st-gen)
                case 0x800: // Kryo 2xx Gold
                case 0x802: // Kryo 385 Gold
                case 0x804: // Kryo 4xx Gold (Snapdragon 720G / RMX2170)
                    return true;
                default:
                    return false;
            }
        }
        if (implementer == 0x48) {
            return part == 0xd40 || part == 0xd41;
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
        TopologyInfo live = CachedLiveTopology.INSTANCE;
        return recommendedBatchThreads(live, decodeThreads,
                Math.min(live.totalCpus, logicalProcessors()));
    }

    /** Pure policy for unit tests matching native {@code choose_batch_threads} without sysfs topology. */
    public static int recommendedBatchThreads(int decodeThreads, int logicalProcessors) {
        return recommendedBatchThreads((List<Integer>) null, decodeThreads, logicalProcessors);
    }

    /** Pure frequency-only overload retained for existing unit tests. */
    public static int recommendedBatchThreads(List<Integer> freqs, int decodeThreads, int logicalProcessors) {
        int hw = Math.max(1, logicalProcessors);
        List<CpuSample> samples = new ArrayList<>(hw);
        for (int i = 0; i < hw; i++) {
            long f = (freqs != null && i < freqs.size() && freqs.get(i) != null) ? freqs.get(i) : 0;
            samples.add(new CpuSample(i, f, 0, -1, -1));
        }
        return recommendedBatchThreads(classifyTopology(samples), decodeThreads, hw);
    }

    /**
     * Topology-aware batch thread policy matching native {@code choose_batch_threads} in
     * {@code cpu_topology.h} (keep both implementations in sync).
     */
    static int recommendedBatchThreads(TopologyInfo topo, int decodeThreads, int totalCpus) {
        int hw = Math.max(1, totalCpus);
        int clampedDecode = Math.max(MIN_THREADS, Math.min(decodeThreads, hw));
        if (clampedDecode <= 1) return 1;

        if (topo != null && topo.kind == TopologyKind.MIXED && !topo.prefillCpus.isEmpty()) {
            int fastCores = topo.prefillCpus.size();
            if (topo.hasConfirmedLittle && fastCores < hw) {
                int target = Math.min(MAX_THREADS, fastCores);
                return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, target), hw));
            }
            if (topo.isTwoCluster && fastCores <= 2 && fastCores < hw) {
                return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, fastCores), hw));
            }
        }
        int recommended = hw <= 4 ? hw : Math.min(6, Math.max(1, (hw * 4) / 5));
        return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, recommended), hw));
    }

    /** Matches native {@code select_pinned_cpus}: returns top-nth fastest CPU IDs or empty. */
    static List<Integer> selectPinnedCpus(TopologyInfo topo, int nth, boolean isBatch) {
        if (topo == null || nth <= 0) return Collections.emptyList();
        List<Integer> preferred = isBatch ? topo.prefillCpus : topo.decodeCpus;
        List<Integer> source = null;
        if (preferred.size() >= nth) {
            source = preferred;
        } else if (!isBatch && topo.prefillCpus.size() >= nth) {
            source = topo.prefillCpus;
        }
        if (source == null) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(source.subList(0, nth)));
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

    /** Checks for ARMv8.6-A Int8 Matrix Multiply ({@code i8mm}, {@code smmla}) in cpuinfo features. */
    public static boolean hasI8mm() {
        return hasI8mm(cpuFeatures());
    }

    static boolean hasI8mm(String features) {
        return hasFeatureToken(features, "i8mm");
    }

    /** Checks for ARMv9.2-A Scalable Matrix Extension ({@code sme}) in cpuinfo features. */
    public static boolean hasSme() {
        return hasSme(cpuFeatures());
    }

    static boolean hasSme(String features) {
        return hasFeatureToken(features, "sme");
    }

    /** Checks for ARMv9.2-A Scalable Matrix Extension 2 ({@code sme2}) in cpuinfo features. */
    public static boolean hasSme2() {
        return hasSme2(cpuFeatures());
    }

    static boolean hasSme2(String features) {
        return hasFeatureToken(features, "sme2");
    }

    /** Human-readable ARM64 ISA feature summary for on-device diagnostics reports. */
    public static String cpuIsaSummary() {
        return cpuIsaSummary(cpuFeatures());
    }

    static String cpuIsaSummary(String features) {
        return "dotprod=" + hasDotProd(features)
                + ", fp16=" + hasFp16(features)
                + ", i8mm=" + hasI8mm(features)
                + ", sme=" + hasSme(features)
                + ", sme2=" + hasSme2(features);
    }

    static List<Integer> parseCpuList(String content, int maxCpus) {
        int cap = Math.max(0, maxCpus);
        List<Integer> ids = new ArrayList<>();
        if (content == null || content.isEmpty() || cap == 0) return ids;
        for (String raw : content.split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            int dash = token.indexOf('-');
            if (dash < 0) {
                int id = parseNonNegDec(token);
                if (id >= 0 && id < cap && !ids.contains(id)) ids.add(id);
            } else {
                int start = parseNonNegDec(token.substring(0, dash).trim());
                int end = parseNonNegDec(token.substring(dash + 1).trim());
                if (start >= 0 && end >= start) {
                    int hi = Math.min(end, cap - 1);
                    for (int id = start; id <= hi; id++) {
                        if (!ids.contains(id)) ids.add(id);
                    }
                }
            }
        }
        Collections.sort(ids);
        return ids;
    }

    static Map<Integer, CpuMidr> parseCpuinfoMidrs(String content, int maxCpus) {
        int cap = Math.max(0, maxCpus);
        Map<Integer, int[]> raw = new HashMap<>();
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
                        if (parsed >= 0) raw.computeIfAbsent(currentCpu, k -> new int[]{-1, -1})[0] = parsed;
                    } else if ("cpu part".equals(key)) {
                        int parsed = parseIntSafe(val);
                        if (parsed >= 0) raw.computeIfAbsent(currentCpu, k -> new int[]{-1, -1})[1] = parsed;
                    }
                }
            }
        }
        Map<Integer, CpuMidr> out = new HashMap<>(raw.size());
        for (Map.Entry<Integer, int[]> e : raw.entrySet()) {
            int[] pair = e.getValue();
            if (pair[0] >= 0 && pair[1] >= 0) {
                out.put(e.getKey(), new CpuMidr(pair[0], pair[1]));
            }
        }
        return out;
    }

    private static int parseNonNegDec(String s) {
        if (s == null || s.isEmpty()) return -1;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return -1;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static int parseIntSafe(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        try {
            return Integer.decode(raw);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static List<Integer> readPossibleCpuIds() {
        String[] paths = new String[] {
            "/sys/devices/system/cpu/possible",
            "/sys/devices/system/cpu/present"
        };
        for (String path : paths) {
            File f = new File(path);
            if (!f.isFile()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                String line = br.readLine();
                if (line != null) {
                    List<Integer> parsed = parseCpuList(line, MAX_SCAN_CPUS);
                    if (!parsed.isEmpty()) return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        int count = Math.min(logicalProcessors(), MAX_SCAN_CPUS);
        List<Integer> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) ids.add(i);
        return ids;
    }

    private static int readSysfsInt(File file) {
        if (!file.isFile()) return 0;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line = br.readLine();
            if (line == null) return 0;
            int val = Integer.parseInt(line.trim());
            return Math.max(0, val);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static TopologyInfo detectLiveTopology() {
        List<Integer> cpuIds = readPossibleCpuIds();
        StringBuilder cpuinfo = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                cpuinfo.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        Map<Integer, CpuMidr> midrs = parseCpuinfoMidrs(cpuinfo.toString(), MAX_SCAN_CPUS);
        File cpuRoot = new File("/sys/devices/system/cpu");
        List<CpuSample> samples = new ArrayList<>(cpuIds.size());
        for (int id : cpuIds) {
            long freq = readSysfsInt(new File(cpuRoot, "cpu" + id + "/cpufreq/cpuinfo_max_freq"));
            int cap = readSysfsInt(new File(cpuRoot, "cpu" + id + "/cpu_capacity"));
            CpuMidr m = midrs.get(id);
            samples.add(new CpuSample(
                    id,
                    freq,
                    cap,
                    m != null ? m.implementer : -1,
                    m != null ? m.part : -1));
        }
        return classifyTopology(samples);
    }
}
