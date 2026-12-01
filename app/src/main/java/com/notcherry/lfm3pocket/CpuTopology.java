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
 * Detects decode-thread defaults from CPU frequency clusters (big / mid cores).
 *
 * <p>Two-cluster phones (e.g. RMX2170 2×A76 + 6×A55) must not count the little
 * cluster. A second cluster is included only when there are three or more
 * distinct max-frequency clusters (big + mid + little). Homogeneous SoCs and
 * missing sysfs fall back to PocketPal's 80%-of-cores rule.
 */
public final class CpuTopology {
    public static final int MAX_THREADS = 8;
    public static final int MIN_THREADS = 1;

    private CpuTopology() {}

    public static int logicalProcessors() {
        return Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /** Recommended decode threads from live sysfs (or PocketPal fallback). */
    public static int recommendedDecodeThreads() {
        return recommendedDecodeThreads(readMaxFrequencies(), logicalProcessors());
    }

    /**
     * Pure policy for unit tests. {@code freqs} is one max-frequency (kHz) per
     * logical CPU; empty means sysfs unavailable.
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

    /**
     * Count cores in the highest cluster; include the second-highest only when
     * there are ≥3 distinct frequency clusters (big+mid+little).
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
        return recommendedBatchThreads(readMaxFrequencies(), decodeThreads, logicalProcessors());
    }

    /** Pure policy for unit tests matching native {@code choose_batch_threads} without sysfs topology. */
    public static int recommendedBatchThreads(int decodeThreads, int logicalProcessors) {
        return recommendedBatchThreads(null, decodeThreads, logicalProcessors);
    }

    /**
     * Topology-aware batch thread policy matching native {@code choose_batch_threads} in
     * {@code native.cpp} (keep both implementations in sync).
     * On 2-cluster big.LITTLE SoCs with <= 2 big cores (e.g. RMX2170 2×A76 + 6×A55), keeping
     * prefill on the big cluster avoids 3:1 busy-spin {@code ggml_barrier} stalls waiting on
     * slow little cores, while 4+4 and 3-cluster SoCs retain ADR 0001 §4's wider 80%/max-6 pool.
     */
    public static int recommendedBatchThreads(List<Integer> freqs, int decodeThreads, int logicalProcessors) {
        int hw = Math.max(1, logicalProcessors);
        int clampedDecode = Math.max(MIN_THREADS, Math.min(decodeThreads, hw));
        if (clampedDecode <= 1) return 1;
        if (freqs != null && freqs.size() >= 2) {
            Map<Integer, Integer> counts = new LinkedHashMap<>();
            List<Integer> sortedUnique = new ArrayList<>();
            for (int f : freqs) {
                if (!counts.containsKey(f)) sortedUnique.add(f);
                counts.put(f, counts.getOrDefault(f, 0) + 1);
            }
            if (sortedUnique.size() == 2) {
                Collections.sort(sortedUnique);
                int fastCores = counts.get(sortedUnique.get(1));
                if (fastCores >= 1 && fastCores <= 2 && fastCores < hw) {
                    return Math.max(MIN_THREADS, Math.min(Math.max(clampedDecode, fastCores), hw));
                }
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

    static List<Integer> readMaxFrequencies() {
        List<Integer> freqs = new ArrayList<>();
        File cpuRoot = new File("/sys/devices/system/cpu");
        File[] children = cpuRoot.listFiles();
        if (children == null) return freqs;
        for (File child : children) {
            String name = child.getName();
            if (!name.startsWith("cpu") || name.length() < 4) continue;
            boolean digits = true;
            for (int i = 3; i < name.length(); i++) {
                if (!Character.isDigit(name.charAt(i))) { digits = false; break; }
            }
            if (!digits) continue;
            File freqFile = new File(child, "cpufreq/cpuinfo_max_freq");
            if (!freqFile.isFile()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(freqFile))) {
                String line = br.readLine();
                if (line == null) continue;
                freqs.add(Integer.parseInt(line.trim()));
            } catch (Exception ignored) {
            }
        }
        return freqs;
    }
}
