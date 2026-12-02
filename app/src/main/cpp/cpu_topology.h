#pragma once

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <fstream>
#include <map>
#include <string>
#include <vector>

namespace hanami::topo {

constexpr int32_t kMaxThreads = 8;

enum class TopologyKind {
    UNIFORM = 0,
    MIXED = 1,
    ALL_BIG = 2,
};

struct CpuMidr {
    int implementer = -1;
    int part = -1;

    bool valid() const { return implementer >= 0 && part >= 0; }
};

struct CpuClusterInfo {
    TopologyKind kind = TopologyKind::UNIFORM;
    // CPUs preferred for single-token decode and ngram-mod draft verification.
    std::vector<int> decode_cpus;
    // CPUs eligible for batched prompt prefill (for ALL_BIG: all logical cores;
    // for MIXED: all performance/non-little cores).
    std::vector<int> prefill_cpus;
    int32_t recommended_decode_threads = 1;
    bool is_two_cluster = false;
};

inline bool is_known_little_core(int implementer, int part) {
    if (implementer == 0x41) { // ARM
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
    if (implementer == 0x51) { // Qualcomm Kryo Silver (A53/A55-based)
        switch (part) {
            case 0x801: // Kryo 2xx Silver
            case 0x803: // Kryo 385 Silver
            case 0x805: // Kryo 4xx Silver (e.g. Snapdragon 720G / RMX2170)
                return true;
            default:
                return false;
        }
    }
    return false;
}

inline bool is_known_perf_core(int implementer, int part) {
    if (implementer == 0x41) { // ARM Cortex-A7x / Cortex-X / C1-Pro/Premium/Ultra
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
    if (implementer == 0x51) { // Qualcomm Kryo Gold / Oryon
        switch (part) {
            case 0x001: // Qualcomm Oryon (Snapdragon 8 Elite)
            case 0x002: // Qualcomm Oryon Gen 3 (Snapdragon 8 Elite Gen 5)
            case 0x800: // Kryo 2xx Gold
            case 0x802: // Kryo 385 Gold
            case 0x804: // Kryo 4xx Gold (e.g. Snapdragon 720G / RMX2170)
                return true;
            default:
                return false;
        }
    }
    if (implementer == 0x53) { // Samsung Mongoose M1-M5
        return part >= 0x001 && part <= 0x004;
    }
    return false;
}

inline int32_t pocket_pal_threads(int32_t hw) {
    if (hw <= 1) return 1;
    if (hw <= 4) return hw;
    return std::max<int32_t>(1, (hw * 4) / 5);
}

inline int32_t clamp_threads(int32_t threads, int32_t hw) {
    const int32_t safe_hw = std::max<int32_t>(1, hw);
    const int32_t upper = std::min<int32_t>(kMaxThreads, safe_hw);
    return std::clamp<int32_t>(threads, 1, upper);
}

// Keep in exact sync with Java CpuTopology.classifyTopology.
inline CpuClusterInfo classify_topology(
        unsigned hw,
        const std::vector<long> & freqs,
        const std::vector<int> & capacities,
        const std::vector<CpuMidr> & midrs) {
    CpuClusterInfo info;
    const int32_t n = static_cast<int32_t>(std::max(1u, hw));
    info.recommended_decode_threads = clamp_threads(pocket_pal_threads(n), n);

    std::map<long, std::vector<int>> by_freq;
    for (int32_t i = 0; i < n && i < static_cast<int32_t>(freqs.size()); ++i) {
        if (freqs[i] > 0) {
            by_freq[freqs[i]].push_back(i);
        }
    }

    auto fill_all_big = [&]() {
        info.kind = TopologyKind::ALL_BIG;
        info.prefill_cpus.clear();
        for (int32_t i = 0; i < n; ++i) {
            info.prefill_cpus.push_back(i);
        }
        if (by_freq.size() >= 3) {
            // e.g. Dimensity 9500s / 9400 (1×X925 + 3×X4 + 4×A720): pin bandwidth-bound
            // single-token decode to the top 2 clusters while prefill uses all 8 big cores.
            auto it = by_freq.rbegin();
            info.decode_cpus.insert(info.decode_cpus.end(), it->second.begin(), it->second.end());
            ++it;
            info.decode_cpus.insert(info.decode_cpus.end(), it->second.begin(), it->second.end());
            std::sort(info.decode_cpus.begin(), info.decode_cpus.end());
            info.recommended_decode_threads = clamp_threads(
                    static_cast<int32_t>(info.decode_cpus.size()), n);
        } else {
            // e.g. Snapdragon 8 Elite (2×Oryon-Prime + 6×Oryon-Perf): all cores are high-perf;
            // keep decode at ~80% (6 on 8-core) across all perf cores and prefill on all 8.
            info.decode_cpus = info.prefill_cpus;
            info.recommended_decode_threads = clamp_threads(pocket_pal_threads(n), n);
        }
    };

    auto fill_mixed = [&](const std::vector<int> & perf_cpus) {
        info.kind = TopologyKind::MIXED;
        info.decode_cpus = perf_cpus;
        info.prefill_cpus = perf_cpus;
        std::sort(info.decode_cpus.begin(), info.decode_cpus.end());
        std::sort(info.prefill_cpus.begin(), info.prefill_cpus.end());
        info.is_two_cluster = (by_freq.size() == 2);
        info.recommended_decode_threads = clamp_threads(
                static_cast<int32_t>(perf_cpus.size()), n);
    };

    // Tier A: ARM/Qualcomm MIDR (implementer + part) per CPU from /proc/cpuinfo.
    if (static_cast<int32_t>(midrs.size()) >= n) {
        int valid_count = 0;
        int perf_count = 0;
        int little_count = 0;
        std::vector<int> non_little;
        for (int32_t i = 0; i < n; ++i) {
            if (!midrs[i].valid()) continue;
            ++valid_count;
            if (is_known_little_core(midrs[i].implementer, midrs[i].part)) {
                ++little_count;
            } else {
                non_little.push_back(i);
                if (is_known_perf_core(midrs[i].implementer, midrs[i].part)) {
                    ++perf_count;
                }
            }
        }
        if (valid_count == n && (perf_count > 0 || little_count > 0)) {
            if (little_count > 0 && !non_little.empty()) {
                fill_mixed(non_little);
                return info;
            }
            if (little_count == 0 && perf_count == n) {
                fill_all_big();
                return info;
            }
            // All cores are known little cores (e.g. 8×A53): fall through to freq/uniform.
        }
    }

    // Tier B: Linux EAS cpu_capacity (0..1024, Android 10+).
    if (static_cast<int32_t>(capacities.size()) >= n) {
        int valid_caps = 0;
        int max_cap = 0;
        int min_cap = 0;
        for (int32_t i = 0; i < n; ++i) {
            if (capacities[i] > 0) {
                ++valid_caps;
                if (max_cap == 0 || capacities[i] > max_cap) max_cap = capacities[i];
                if (min_cap == 0 || capacities[i] < min_cap) min_cap = capacities[i];
            }
        }
        if (valid_caps == n && max_cap > 0) {
            std::vector<int> perf_cpus;
            for (int32_t i = 0; i < n; ++i) {
                if (capacities[i] * 2 >= max_cap) {
                    perf_cpus.push_back(i);
                }
            }
            if (!perf_cpus.empty() && static_cast<int32_t>(perf_cpus.size()) < n) {
                fill_mixed(perf_cpus);
                return info;
            }
            if (static_cast<int32_t>(perf_cpus.size()) == n &&
                (by_freq.size() >= 2 || min_cap < max_cap)) {
                fill_all_big();
                return info;
            }
        }
    }

    // Tier C: Frequency-cluster fallback (legacy behavior when MIDR & cpu_capacity are absent).
    if (by_freq.size() >= 2) {
        std::vector<int> fast;
        auto it = by_freq.rbegin();
        fast.insert(fast.end(), it->second.begin(), it->second.end());
        if (by_freq.size() >= 3) {
            ++it;
            fast.insert(fast.end(), it->second.begin(), it->second.end());
        }
        fill_mixed(fast);
        return info;
    }

    return info;
}

inline int32_t choose_batch_threads(const CpuClusterInfo & topo, int32_t decode_threads, unsigned cpu) {
    const int32_t hw = static_cast<int32_t>(std::max(1u, cpu));
    const int32_t clamped_decode = std::clamp(decode_threads, 1, hw);
    if (clamped_decode <= 1) return 1;

    if (topo.kind == TopologyKind::ALL_BIG) {
        const int32_t target = std::min<int32_t>(kMaxThreads, hw);
        return std::clamp(std::max(clamped_decode, target), 1, hw);
    }

    if (topo.kind == TopologyKind::MIXED && !topo.prefill_cpus.empty()) {
        const int32_t fast_cores = static_cast<int32_t>(topo.prefill_cpus.size());
        // On 2-cluster big.LITTLE SoCs with <= 2 big cores (e.g. RMX2170 2×A76 + 6×A55),
        // keeping prefill on the big cluster avoids 3:1 busy-spin ggml_barrier stalls.
        if (topo.is_two_cluster && fast_cores >= 1 && fast_cores <= 2 && fast_cores < hw) {
            return std::clamp(std::max(clamped_decode, fast_cores), 1, hw);
        }
        // On modern multi-cluster SoCs with >= 6 big/mid cores (e.g. SD 8 Gen 3 1+3+2+2,
        // Exynos 2400/2500 1+2+3+4), pin prefill exclusively to the big/mid cluster.
        if (fast_cores >= 6 && fast_cores < hw) {
            const int32_t target = std::min<int32_t>(kMaxThreads, fast_cores);
            return std::clamp(std::max(clamped_decode, target), 1, hw);
        }
    }

    const int32_t recommended = hw <= 4 ? hw : std::min<int32_t>(6, std::max<int32_t>(1, (hw * 4) / 5));
    return std::clamp(std::max(clamped_decode, recommended), 1, hw);
}

inline std::vector<CpuMidr> parse_cpuinfo_midrs(const std::string & content, int32_t cap) {
    std::vector<CpuMidr> out(static_cast<size_t>(std::max<int32_t>(0, cap)));
    int current_cpu = -1;
    std::size_t pos = 0;
    while (pos < content.size()) {
        std::size_t end = content.find('\n', pos);
        if (end == std::string::npos) end = content.size();
        std::string line = content.substr(pos, end - pos);
        pos = end + 1;

        std::size_t colon = line.find(':');
        if (colon == std::string::npos) continue;

        auto trim = [](std::string s) {
            std::size_t b = 0;
            while (b < s.size() && std::isspace(static_cast<unsigned char>(s[b]))) ++b;
            std::size_t e = s.size();
            while (e > b && std::isspace(static_cast<unsigned char>(s[e - 1]))) --e;
            return s.substr(b, e - b);
        };

        std::string key = trim(line.substr(0, colon));
        std::string val = trim(line.substr(colon + 1));
        for (char & c : key) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));

        auto parse_int = [](const std::string & s, int & dst) -> bool {
            if (s.empty()) return false;
            try {
                std::size_t idx = 0;
                int v = std::stoi(s, &idx, 0);
                if (idx == 0) return false;
                dst = v;
                return true;
            } catch (...) {
                return false;
            }
        };

        if (key == "processor") {
            int cpu_idx = -1;
            current_cpu = (parse_int(val, cpu_idx) && cpu_idx >= 0 && cpu_idx < cap) ? cpu_idx : -1;
        } else if (current_cpu >= 0) {
            int parsed = -1;
            if (key == "cpu implementer" && parse_int(val, parsed)) {
                out[static_cast<size_t>(current_cpu)].implementer = parsed;
            } else if (key == "cpu part" && parse_int(val, parsed)) {
                out[static_cast<size_t>(current_cpu)].part = parsed;
            }
        }
    }
    return out;
}

inline CpuClusterInfo detect_cpu_clusters(unsigned hw, unsigned max_cpus) {
    const unsigned cap = std::min(std::max(1u, hw), std::max(1u, max_cpus));
    std::vector<long> freqs(cap, 0);
    std::vector<int> caps(cap, 0);
    for (unsigned i = 0; i < cap; ++i) {
        {
            std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq");
            long freq = 0;
            if (f >> freq && freq > 0) freqs[i] = freq;
        }
        {
            std::ifstream c("/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpu_capacity");
            int capacity = 0;
            if (c >> capacity && capacity > 0) caps[i] = capacity;
        }
    }
    std::vector<CpuMidr> midrs;
    {
        std::ifstream cpuinfo("/proc/cpuinfo");
        if (cpuinfo) {
            std::string content((std::istreambuf_iterator<char>(cpuinfo)),
                                std::istreambuf_iterator<char>());
            midrs = parse_cpuinfo_midrs(content, static_cast<int32_t>(cap));
        }
    }
    return classify_topology(cap, freqs, caps, midrs);
}

inline std::string format_topology_tag(const CpuClusterInfo & topo, unsigned hw) {
    const int32_t safe_hw = static_cast<int32_t>(std::max(1u, hw));
    const int32_t dec = topo.recommended_decode_threads;
    const int32_t pp = choose_batch_threads(topo, dec, hw);
    if (topo.kind == TopologyKind::ALL_BIG) {
        return "allbig:" + std::to_string(topo.prefill_cpus.size()) + "/" + std::to_string(safe_hw)
                + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
    }
    if (topo.kind == TopologyKind::MIXED && !topo.prefill_cpus.empty()) {
        return std::string(topo.is_two_cluster ? "2cl:" : "mixed:")
                + std::to_string(topo.prefill_cpus.size()) + "/" + std::to_string(safe_hw)
                + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
    }
    return "uniform:" + std::to_string(safe_hw)
            + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
}

} // namespace hanami::topo
