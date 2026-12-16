package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.CpuTopology.CpuSample
import com.notcherry.lfm3pocket.CpuTopology.TopologyInfo
import com.notcherry.lfm3pocket.CpuTopology.TopologyKind
import com.notcherry.lfm3pocket.CpuTopology.clampThreads
import com.notcherry.lfm3pocket.CpuTopology.isKnownLittleCore
import com.notcherry.lfm3pocket.CpuTopology.isKnownPerfCore
import com.notcherry.lfm3pocket.CpuTopology.pocketPalThreads
import java.util.Collections

/**
 * Three-tier topology classifier split out of [CpuTopology] (ADR 0070 file-size split).
 * Bodies moved verbatim; kept in exact sync with `app/src/main/cpp/cpu_topology.h`
 * via the shared parity vectors.
 */
internal object CpuTopologyClassifier {
    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "LoopWithTooManyJumpStatements",
        "NestedBlockDepth",
        "ComplexCondition",
        "ReturnCount",
    )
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
}
