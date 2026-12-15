@file:Suppress("TooManyFunctions")

package com.notcherry.lfm3pocket

import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.util.Collections
import java.util.Locale
import kotlin.math.floor

/**
 * Detects decode and batched-prefill thread defaults from SoC CPU topology.
 *
 * Uses a three-tier classifier kept in exact sync with `app/src/main/cpp/cpu_topology.h`
 * (verified by shared parity test vectors in `cpu_topology_parity_vectors.tsv`):
 * 1. Per-CPU ARM/Qualcomm/HiSilicon/Samsung MIDR (`CPU implementer` + `CPU part`
 *    from `/proc/cpuinfo`) over real `/sys/devices/system/cpu/possible` CPU IDs,
 *    tolerating hotplugged/offline cores.
 * 2. Linux EAS `cpu_capacity` (`0..1024`, Android 10+) where cores below 50% of
 *    max capacity are classified as little cores.
 * 3. Frequency-cluster fallback (`cpuinfo_max_freq`) when neither MIDR nor capacity is
 *    available.
 */
// Mechanical conversion (ADR 0070): classifier, parity vectors, and Java surface preserved as-is.
@Suppress("LargeClass")
object CpuTopology {
    const val MAX_THREADS = 8
    const val MIN_THREADS = 1
    private const val MAX_SCAN_CPUS = 128

    enum class TopologyKind { UNIFORM, MIXED, ALL_BIG }

    class CpuMidr(
        @JvmField val implementer: Int,
        @JvmField val part: Int,
    ) {
        fun isValid(): Boolean = implementer >= 0 && part >= 0
    }

    class CpuSample(
        @JvmField val cpuId: Int,
        @JvmField val maxFreqKhz: Long,
        @JvmField val capacity: Int,
        @JvmField val implementer: Int,
        @JvmField val part: Int,
    ) {
        fun hasMidr(): Boolean = implementer >= 0 && part >= 0
    }

    @Suppress("LongParameterList")
    class TopologyInfo(
        @JvmField val kind: TopologyKind,
        decodeCpus: List<Int>,
        prefillCpus: List<Int>,
        totalCpus: Int,
        @JvmField val recommendedDecodeThreads: Int,
        @JvmField val hasConfirmedLittle: Boolean,
        @JvmField val isTwoCluster: Boolean,
    ) {
        @JvmField val decodeCpus: List<Int> = Collections.unmodifiableList(ArrayList(decodeCpus))

        @JvmField val prefillCpus: List<Int> = Collections.unmodifiableList(ArrayList(prefillCpus))

        @JvmField val totalCpus: Int = maxOf(1, totalCpus)
    }

    private object CachedLiveTopology {
        val INSTANCE: TopologyInfo = detectLiveTopology()
    }

    @JvmStatic
    fun logicalProcessors(): Int = maxOf(1, Runtime.getRuntime().availableProcessors())

    /** Recommended decode threads from cached live sysfs + /proc/cpuinfo (or PocketPal fallback). */
    @JvmStatic
    fun recommendedDecodeThreads(): Int {
        val live = CachedLiveTopology.INSTANCE
        return clampThreads(live.recommendedDecodeThreads, minOf(live.totalCpus, logicalProcessors()))
    }

    /**
     * Pure frequency-only policy retained for existing unit tests.
     * `freqs` is one max-frequency (kHz) per logical CPU; empty means sysfs unavailable.
     */
    @JvmStatic
    fun recommendedDecodeThreads(
        freqs: List<Int>?,
        logicalProcessors: Int,
    ): Int {
        val logical = maxOf(1, logicalProcessors)
        var recommended: Int
        if (freqs == null || freqs.size < 2) {
            recommended = pocketPalThreads(logical)
        } else {
            recommended = threadsFromFrequencyClusters(freqs)
            if (recommended < 1) recommended = pocketPalThreads(logical)
        }
        return clampThreads(recommended, logical)
    }

    /** Full three-tier pure policy matching native `classify_topology`. */
    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "LoopWithTooManyJumpStatements",
        "NestedBlockDepth",
        "ComplexCondition",
        "ReturnCount",
    )
    @JvmStatic
    fun classifyTopology(rawCpus: List<CpuSample>?): TopologyInfo {
        val cpus = ArrayList<CpuSample>()
        if (rawCpus != null) {
            for (s in rawCpus) {
                @Suppress("SENSELESS_COMPARISON")
                if (s != null && s.cpuId >= 0) cpus.add(s)
            }
        }
        val n = maxOf(1, cpus.size)
        val defaultDecode = clampThreads(pocketPalThreads(n), n)
        if (cpus.isEmpty()) {
            return TopologyInfo(
                TopologyKind.UNIFORM,
                Collections.emptyList(),
                Collections.emptyList(),
                n,
                defaultDecode,
                false,
                false,
            )
        }

        val byFreq = LinkedHashMap<Long, MutableList<Int>>()
        val sortedUniqueFreqs = ArrayList<Long>()
        for (i in cpus.indices) {
            val f = cpus[i].maxFreqKhz
            if (f > 0) {
                if (!byFreq.containsKey(f)) {
                    sortedUniqueFreqs.add(f)
                    byFreq[f] = ArrayList()
                }
                byFreq[f]?.add(i)
            }
        }
        Collections.sort(sortedUniqueFreqs)

        // Tier A: ARM/Qualcomm/HiSilicon/Samsung MIDR per CPU (tolerates offline CPU gaps).
        var validMidrs = 0
        var perfMidrs = 0
        var littleMidrs = 0
        val freqClass = HashMap<Long, Int>()
        val capClass = HashMap<Int, Int>()
        for (c in cpus) {
            if (!c.hasMidr()) continue
            validMidrs++
            if (isKnownLittleCore(c.implementer, c.part)) {
                littleMidrs++
                recordHint(freqClass, c.maxFreqKhz, -1)
                recordHint(capClass, c.capacity, -1)
            } else {
                if (isKnownPerfCore(c.implementer, c.part)) {
                    perfMidrs++
                }
                recordHint(freqClass, c.maxFreqKhz, 1)
                recordHint(capClass, c.capacity, 1)
            }
        }
        val hasUnrecognizedMidrs = validMidrs > 0 && perfMidrs == 0 && littleMidrs == 0
        if (validMidrs > 0 && (perfMidrs > 0 || littleMidrs > 0)) {
            val nonLittleIdxs = ArrayList<Int>()
            var totalLittle = 0
            for (i in cpus.indices) {
                val c = cpus[i]
                if (c.hasMidr()) {
                    if (isKnownLittleCore(c.implementer, c.part)) {
                        totalLittle++
                    } else {
                        nonLittleIdxs.add(i)
                    }
                } else {
                    var inferred = 0
                    if (c.maxFreqKhz > 0 && freqClass.containsKey(c.maxFreqKhz)) {
                        inferred = freqClass[c.maxFreqKhz] ?: 0
                    }
                    if (inferred == 0 && c.capacity > 0 && capClass.containsKey(c.capacity)) {
                        inferred = capClass[c.capacity] ?: 0
                    }
                    if (inferred < 0) {
                        totalLittle++
                    } else if (inferred > 0) {
                        nonLittleIdxs.add(i)
                    }
                }
            }
            if (totalLittle > 0 && nonLittleIdxs.isNotEmpty()) {
                return buildMixedInfo(cpus, nonLittleIdxs, n, sortedUniqueFreqs.size == 2, true)
            }
            if (totalLittle == 0 && perfMidrs == validMidrs) {
                return buildAllBigInfo(cpus, n, byFreq, sortedUniqueFreqs)
            }
        }

        // Tier B: Linux EAS cpu_capacity (0..1024, Android 10+).
        var validCaps = 0
        var maxCap = 0
        var minCap = 0
        for (c in cpus) {
            if (c.capacity > 0) {
                validCaps++
                if (maxCap == 0 || c.capacity > maxCap) maxCap = c.capacity
                if (minCap == 0 || c.capacity < minCap) minCap = c.capacity
            }
        }
        if (validCaps >= 2 && maxCap > 0) {
            val perfIdxs = ArrayList<Int>()
            var littleCaps = 0
            for (i in cpus.indices) {
                val cap = cpus[i].capacity
                if (cap <= 0) continue
                if (cap * 2 >= maxCap) perfIdxs.add(i) else littleCaps++
            }
            if (littleCaps > 0 && perfIdxs.isNotEmpty()) {
                return buildMixedInfo(cpus, perfIdxs, n, sortedUniqueFreqs.size == 2, true)
            }
            if (littleCaps == 0 && perfIdxs.size == validCaps &&
                (sortedUniqueFreqs.size >= 2 || minCap < maxCap)
            ) {
                return buildAllBigInfo(cpus, n, byFreq, sortedUniqueFreqs)
            }
        }

        // Tier C: Frequency-cluster fallback when MIDR and cpu_capacity are unavailable.
        // Skip narrowing when MIDRs were readable but unrecognized (e.g. a future SoC) so a
        // 2+6 all-big CPU without cpu_capacity falls back to UNIFORM (80%/max-6) rather than 2/2.
        if (!hasUnrecognizedMidrs && sortedUniqueFreqs.size >= 2) {
            val fastIdxs = ArrayList<Int>()
            byFreq[sortedUniqueFreqs[sortedUniqueFreqs.size - 1]]?.let { fastIdxs.addAll(it) }
            if (sortedUniqueFreqs.size >= 3) {
                byFreq[sortedUniqueFreqs[sortedUniqueFreqs.size - 2]]?.let { fastIdxs.addAll(it) }
            }
            return buildMixedInfo(cpus, fastIdxs, n, sortedUniqueFreqs.size == 2, false)
        }

        return TopologyInfo(
            TopologyKind.UNIFORM,
            Collections.emptyList(),
            Collections.emptyList(),
            n,
            defaultDecode,
            false,
            false,
        )
    }

    private fun <K : Number> recordHint(
        map: MutableMap<K, Int>,
        key: K,
        cls: Int,
    ) {
        if (key.toLong() <= 0) return
        val existing = map[key]
        if (existing == null) {
            map[key] = cls
        } else if (existing != cls) {
            map[key] = 0
        }
    }

    private fun toCpuIdsDescPerf(
        cpus: List<CpuSample>,
        idxs: List<Int>,
    ): List<Int> {
        val copy = ArrayList(idxs)
        copy.sortWith { a, b ->
            val ca = cpus[a]
            val cb = cpus[b]
            when {
                ca.capacity != cb.capacity -> cb.capacity.compareTo(ca.capacity)
                ca.maxFreqKhz != cb.maxFreqKhz -> cb.maxFreqKhz.compareTo(ca.maxFreqKhz)
                else -> cb.cpuId.compareTo(ca.cpuId)
            }
        }
        val ids = ArrayList<Int>(copy.size)
        for (idx in copy) ids.add(cpus[idx].cpuId)
        return ids
    }

    private fun buildAllBigInfo(
        cpus: List<CpuSample>,
        n: Int,
        byFreq: Map<Long, List<Int>>,
        sortedUniqueFreqs: List<Long>,
    ): TopologyInfo {
        val allIdxs = ArrayList<Int>(cpus.size)
        for (i in cpus.indices) allIdxs.add(i)
        val prefillIds = toCpuIdsDescPerf(cpus, allIdxs)
        val decodeIds: List<Int>
        val decodeThreads: Int
        if (sortedUniqueFreqs.size >= 3) {
            val topIdxs = ArrayList<Int>()
            byFreq[sortedUniqueFreqs[sortedUniqueFreqs.size - 1]]?.let { topIdxs.addAll(it) }
            byFreq[sortedUniqueFreqs[sortedUniqueFreqs.size - 2]]?.let { topIdxs.addAll(it) }
            decodeIds = toCpuIdsDescPerf(cpus, topIdxs)
            decodeThreads = clampThreads(decodeIds.size, n)
        } else {
            decodeIds = prefillIds
            decodeThreads = clampThreads(pocketPalThreads(n), n)
        }
        return TopologyInfo(TopologyKind.ALL_BIG, decodeIds, prefillIds, n, decodeThreads, false, false)
    }

    private fun buildMixedInfo(
        cpus: List<CpuSample>,
        perfIdxs: List<Int>,
        n: Int,
        isTwoCluster: Boolean,
        confirmedLittle: Boolean,
    ): TopologyInfo {
        val perfIds = toCpuIdsDescPerf(cpus, perfIdxs)
        return TopologyInfo(
            TopologyKind.MIXED,
            perfIds,
            perfIds,
            n,
            clampThreads(perfIds.size, n),
            confirmedLittle,
            isTwoCluster,
        )
    }

    // Verified against Linux arch/arm64/include/asm/cputype.h and util-linux lscpu-arm.c.
    @Suppress("ReturnCount")
    @JvmStatic
    fun isKnownLittleCore(
        implementer: Int,
        part: Int,
    ): Boolean {
        if (implementer == 0x41) {
            return when (part) {
                0xd01, // Cortex-A32
                0xd02, // Cortex-A34
                0xd03, // Cortex-A53
                0xd04, // Cortex-A35
                0xd05, // Cortex-A55
                0xd46, // Cortex-A510
                0xd80, // Cortex-A520
                0xd88, // Cortex-A520AE
                0xd8a, // Arm C1-Nano
                0xd8f, // Cortex-A320
                -> true
                else -> false
            }
        }
        if (implementer == 0x51) {
            return when (part) {
                0x801, // Kryo 2xx Silver
                0x803, // Kryo 385 Silver
                0x805, // Kryo 4xx Silver (Snapdragon 720G / RMX2170)
                -> true
                else -> false
            }
        }
        return false
    }

    @Suppress("ReturnCount")
    @JvmStatic
    fun isKnownPerfCore(
        implementer: Int,
        part: Int,
    ): Boolean {
        if (implementer == 0x41) {
            return when (part) {
                0xd07, // Cortex-A57
                0xd08, // Cortex-A72
                0xd09, // Cortex-A73
                0xd0a, // Cortex-A75
                0xd0b, // Cortex-A76
                0xd0d, // Cortex-A77
                0xd41, // Cortex-A78
                0xd42, // Cortex-A78AE
                0xd44, // Cortex-X1
                0xd47, // Cortex-A710
                0xd48, // Cortex-X2
                0xd4b, // Cortex-A78C
                0xd4c, // Cortex-X1C
                0xd4d, // Cortex-A715
                0xd4e, // Cortex-X3
                0xd81, // Cortex-A720
                0xd82, // Cortex-X4
                0xd85, // Cortex-X925
                0xd87, // Cortex-A725
                0xd89, // Cortex-A720AE
                0xd8b, // Arm C1-Pro
                0xd8c, // Arm C1-Ultra
                0xd90, // Arm C1-Premium
                -> true
                else -> false
            }
        }
        if (implementer == 0x51) {
            return when (part) {
                0x001, // Qualcomm Oryon (Snapdragon 8 Elite)
                0x002, // Qualcomm Oryon-2 (util-linux lscpu-arm.c)
                0x201, // Kryo (1st-gen)
                0x205, // Kryo (1st-gen)
                0x211, // Kryo (1st-gen)
                0x800, // Kryo 2xx Gold
                0x802, // Kryo 385 Gold
                0x804, // Kryo 4xx Gold (Snapdragon 720G / RMX2170)
                -> true
                else -> false
            }
        }
        if (implementer == 0x48) {
            return part == 0xd40 || part == 0xd41
        }
        if (implementer == 0x53) {
            return part in 0x001..0x004
        }
        return false
    }

    /**
     * Count cores in the highest cluster; include the second-highest only when
     * there are >= 3 distinct frequency clusters (big+mid+little).
     */
    @JvmStatic
    fun threadsFromFrequencyClusters(freqs: List<Int>): Int {
        val counts = LinkedHashMap<Int, Int>()
        val sortedUnique = ArrayList<Int>()
        for (f in freqs) {
            if (!counts.containsKey(f)) sortedUnique.add(f)
            counts[f] = (counts[f] ?: 0) + 1
        }
        if (sortedUnique.isEmpty()) return 0
        Collections.sort(sortedUnique)
        val highest = sortedUnique[sortedUnique.size - 1]
        var threads = counts[highest] ?: 0
        if (sortedUnique.size >= 3) {
            val mid = sortedUnique[sortedUnique.size - 2]
            threads += counts[mid] ?: 0
        }
        return threads
    }

    /** PocketPal deviceCapabilities.getRecommendedThreadCount */
    @JvmStatic
    fun pocketPalThreads(logical: Int): Int =
        if (logical <= 4) logical else maxOf(1, floor(logical * 0.8).toInt())

    @JvmStatic
    fun clampThreads(threads: Int): Int = clampThreads(threads, logicalProcessors())

    @JvmStatic
    fun clampThreads(
        threads: Int,
        logicalProcessors: Int,
    ): Int {
        val logical = maxOf(1, logicalProcessors)
        val capped = minOf(threads, minOf(MAX_THREADS, logical))
        return maxOf(MIN_THREADS, capped)
    }

    /** Recommended batched prefill threads matching native `choose_batch_threads`. */
    @JvmStatic
    fun recommendedBatchThreads(decodeThreads: Int): Int {
        val live = CachedLiveTopology.INSTANCE
        return recommendedBatchThreads(live, decodeThreads, minOf(live.totalCpus, logicalProcessors()))
    }

    /** Pure policy for unit tests matching native `choose_batch_threads` without sysfs topology. */
    @JvmStatic
    fun recommendedBatchThreads(
        decodeThreads: Int,
        logicalProcessors: Int,
    ): Int = recommendedBatchThreads(null as List<Int>?, decodeThreads, logicalProcessors)

    /** Pure frequency-only overload retained for existing unit tests. */
    @JvmStatic
    fun recommendedBatchThreads(
        freqs: List<Int?>?,
        decodeThreads: Int,
        logicalProcessors: Int,
    ): Int {
        val hw = maxOf(1, logicalProcessors)
        val samples = ArrayList<CpuSample>(hw)
        for (i in 0 until hw) {
            val f: Long = freqs?.getOrNull(i)?.toLong() ?: 0
            samples.add(CpuSample(i, f, 0, -1, -1))
        }
        return recommendedBatchThreads(classifyTopology(samples), decodeThreads, hw)
    }

    /**
     * Topology-aware batch thread policy matching native `choose_batch_threads` in
     * `cpu_topology.h` (keep both implementations in sync).
     */
    @Suppress("ReturnCount")
    @JvmStatic
    fun recommendedBatchThreads(
        topo: TopologyInfo?,
        decodeThreads: Int,
        totalCpus: Int,
    ): Int {
        val hw = maxOf(1, totalCpus)
        val clampedDecode = maxOf(MIN_THREADS, minOf(decodeThreads, hw))
        if (clampedDecode <= 1) return 1

        if (topo != null && topo.kind == TopologyKind.MIXED && topo.prefillCpus.isNotEmpty()) {
            val fastCores = topo.prefillCpus.size
            if (topo.hasConfirmedLittle && fastCores < hw) {
                val target = minOf(MAX_THREADS, fastCores)
                return maxOf(MIN_THREADS, minOf(maxOf(clampedDecode, target), hw))
            }
            if (topo.isTwoCluster && fastCores <= 2 && fastCores < hw) {
                return maxOf(MIN_THREADS, minOf(maxOf(clampedDecode, fastCores), hw))
            }
        }
        val recommended = if (hw <= 4) hw else minOf(6, maxOf(1, (hw * 4) / 5))
        return maxOf(MIN_THREADS, minOf(maxOf(clampedDecode, recommended), hw))
    }

    /** Matches native `select_pinned_cpus`: returns top-nth fastest CPU IDs or empty. */
    @Suppress("ReturnCount")
    @JvmStatic
    fun selectPinnedCpus(
        topo: TopologyInfo?,
        nth: Int,
        isBatch: Boolean,
    ): List<Int> {
        if (topo == null || nth <= 0) return Collections.emptyList()
        val preferred = if (isBatch) topo.prefillCpus else topo.decodeCpus
        var source: List<Int>? = null
        if (preferred.size >= nth) {
            source = preferred
        } else if (!isBatch && topo.prefillCpus.size >= nth) {
            source = topo.prefillCpus
        }
        if (source == null) return Collections.emptyList()
        return Collections.unmodifiableList(ArrayList(source.subList(0, nth)))
    }

    @Suppress("NestedBlockDepth")
    @JvmStatic
    fun cpuFeatures(): String {
        val features = StringBuilder()
        try {
            BufferedReader(FileReader("/proc/cpuinfo")).use { br ->
                while (true) {
                    val line = br.readLine() ?: break
                    val lower = line.trim { it <= ' ' }.lowercase(Locale.ROOT)
                    if (lower.startsWith("features") || lower.startsWith("flags")) {
                        val idx = lower.indexOf(':')
                        if (idx >= 0 && idx + 1 < lower.length) {
                            features.append(lower.substring(idx + 1).trim { it <= ' ' }).append(' ')
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return features.toString().trim { it <= ' ' }
    }

    @Suppress("ReturnCount")
    @JvmStatic
    fun hasFeatureToken(
        features: String?,
        token: String?,
    ): Boolean {
        if (features == null || token == null || token.isEmpty()) return false
        val target = token.lowercase(Locale.ROOT)
        for (part in java.util.regex.Pattern.compile("\\s+").split(features.lowercase(Locale.ROOT))) {
            if (target == part) return true
        }
        return false
    }

    @JvmStatic
    fun hasDotProd(): Boolean = hasDotProd(cpuFeatures())

    @JvmStatic
    fun hasDotProd(features: String?): Boolean =
        hasFeatureToken(features, "asimddp") || hasFeatureToken(features, "dotprod")

    /**
     * Checks for ARMv8.2-A vector FP16 arithmetic (`asimdhp`), required by ggml's
     * `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC` kernels (`fmla v0.8h`). Scalar
     * `fphp` alone is intentionally excluded.
     */
    @JvmStatic
    fun hasFp16(): Boolean = hasFp16(cpuFeatures())

    @JvmStatic
    fun hasFp16(features: String?): Boolean = hasFeatureToken(features, "asimdhp")

    /** Checks for ARMv8.6-A Int8 Matrix Multiply (`i8mm`, `smmla`) in cpuinfo features. */
    @JvmStatic
    fun hasI8mm(): Boolean = hasI8mm(cpuFeatures())

    @JvmStatic
    fun hasI8mm(features: String?): Boolean = hasFeatureToken(features, "i8mm")

    /** Checks for ARMv9.2-A Scalable Matrix Extension (`sme`) in cpuinfo features. */
    @JvmStatic
    fun hasSme(): Boolean = hasSme(cpuFeatures())

    @JvmStatic
    fun hasSme(features: String?): Boolean = hasFeatureToken(features, "sme")

    /** Checks for ARMv9.2-A Scalable Matrix Extension 2 (`sme2`) in cpuinfo features. */
    @JvmStatic
    fun hasSme2(): Boolean = hasSme2(cpuFeatures())

    @JvmStatic
    fun hasSme2(features: String?): Boolean = hasFeatureToken(features, "sme2")

    /** Human-readable ARM64 ISA feature summary for on-device diagnostics reports. */
    @JvmStatic
    fun cpuIsaSummary(): String = cpuIsaSummary(cpuFeatures())

    @JvmStatic
    fun cpuIsaSummary(features: String?): String =
        "dotprod=" + hasDotProd(features) +
            ", fp16=" + hasFp16(features) +
            ", i8mm=" + hasI8mm(features) +
            ", sme=" + hasSme(features) +
            ", sme2=" + hasSme2(features)

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    @JvmStatic
    fun parseCpuList(
        content: String?,
        maxCpus: Int,
    ): List<Int> {
        val cap = maxOf(0, maxCpus)
        val ids = ArrayList<Int>()
        if (content == null || content.isEmpty() || cap == 0) return ids
        for (raw in java.util.regex.Pattern.compile(",").split(content)) {
            val token = raw.trim { it <= ' ' }
            if (token.isEmpty()) continue
            val dash = token.indexOf('-')
            if (dash < 0) {
                val id = parseNonNegDec(token)
                if (id >= 0 && id < cap && !ids.contains(id)) ids.add(id)
            } else {
                val start = parseNonNegDec(token.substring(0, dash).trim { it <= ' ' })
                val end = parseNonNegDec(token.substring(dash + 1).trim { it <= ' ' })
                if (start >= 0 && end >= start) {
                    val hi = minOf(end, cap - 1)
                    for (id in start..hi) {
                        if (!ids.contains(id)) ids.add(id)
                    }
                }
            }
        }
        Collections.sort(ids)
        return ids
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    @JvmStatic
    fun parseCpuinfoMidrs(
        content: String?,
        maxCpus: Int,
    ): Map<Int, CpuMidr> {
        val cap = maxOf(0, maxCpus)
        val raw = HashMap<Int, IntArray>()
        if (content != null && content.isNotEmpty()) {
            var currentCpu = -1
            for (line in java.util.regex.Pattern.compile("\n").split(content)) {
                val colon = line.indexOf(':')
                if (colon < 0) continue
                val key = line.substring(0, colon).trim { it <= ' ' }.lowercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim { it <= ' ' }
                if ("processor" == key) {
                    val idx = parseIntSafe(value)
                    currentCpu = if (idx >= 0 && idx < cap) idx else -1
                } else if (currentCpu >= 0) {
                    if ("cpu implementer" == key) {
                        val parsed = parseIntSafe(value)
                        if (parsed >= 0) raw.getOrPut(currentCpu) { intArrayOf(-1, -1) }[0] = parsed
                    } else if ("cpu part" == key) {
                        val parsed = parseIntSafe(value)
                        if (parsed >= 0) raw.getOrPut(currentCpu) { intArrayOf(-1, -1) }[1] = parsed
                    }
                }
            }
        }
        val out = HashMap<Int, CpuMidr>(raw.size)
        for ((key, pair) in raw) {
            if (pair[0] >= 0 && pair[1] >= 0) {
                out[key] = CpuMidr(pair[0], pair[1])
            }
        }
        return out
    }

    @Suppress("ReturnCount")
    private fun parseNonNegDec(s: String?): Int {
        if (s == null || s.isEmpty()) return -1
        for (ch in s) {
            if (!Character.isDigit(ch)) return -1
        }
        return try {
            s.toInt()
        } catch (_: NumberFormatException) {
            -1
        }
    }

    private fun parseIntSafe(raw: String?): Int {
        if (raw == null || raw.isEmpty()) return -1
        return try {
            Integer.decode(raw)
        } catch (_: NumberFormatException) {
            -1
        }
    }

    @Suppress("NestedBlockDepth")
    private fun readPossibleCpuIds(): List<Int> {
        val paths =
            arrayOf(
                "/sys/devices/system/cpu/possible",
                "/sys/devices/system/cpu/present",
            )
        for (path in paths) {
            val file = File(path)
            if (!file.isFile) continue
            try {
                BufferedReader(FileReader(file)).use { br ->
                    val line = br.readLine()
                    if (line != null) {
                        val parsed = parseCpuList(line, MAX_SCAN_CPUS)
                        if (parsed.isNotEmpty()) return parsed
                    }
                }
            } catch (_: Exception) {
            }
        }
        val count = minOf(logicalProcessors(), MAX_SCAN_CPUS)
        val ids = ArrayList<Int>(count)
        for (i in 0 until count) ids.add(i)
        return ids
    }

    @Suppress("ReturnCount")
    private fun readSysfsInt(file: File): Int {
        if (!file.isFile) return 0
        return try {
            BufferedReader(FileReader(file)).use { br ->
                val line = br.readLine() ?: return 0
                val value = line.trim { it <= ' ' }.toInt()
                maxOf(0, value)
            }
        } catch (_: Exception) {
            0
        }
    }

    @Suppress("UnusedPrivateMember")
    private fun detectLiveTopology(): TopologyInfo {
        val cpuIds = readPossibleCpuIds()
        val cpuinfo = StringBuilder()
        try {
            BufferedReader(FileReader("/proc/cpuinfo")).use { br ->
                while (true) {
                    val line = br.readLine() ?: break
                    cpuinfo.append(line).append('\n')
                }
            }
        } catch (_: Exception) {
        }
        val midrs = parseCpuinfoMidrs(cpuinfo.toString(), MAX_SCAN_CPUS)
        val cpuRoot = File("/sys/devices/system/cpu")
        val samples = ArrayList<CpuSample>(cpuIds.size)
        for (id in cpuIds) {
            val freq = readSysfsInt(File(cpuRoot, "cpu" + id + "/cpufreq/cpuinfo_max_freq"))
            val cap = readSysfsInt(File(cpuRoot, "cpu" + id + "/cpu_capacity"))
            val m = midrs[id]
            samples.add(
                CpuSample(
                    id,
                    freq.toLong(),
                    cap,
                    m?.implementer ?: -1,
                    m?.part ?: -1,
                ),
            )
        }
        return classifyTopology(samples)
    }
}
