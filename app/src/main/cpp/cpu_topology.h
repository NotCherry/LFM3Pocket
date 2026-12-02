#pragma once

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <fstream>
#include <map>
#include <string>
#include <unordered_map>
#include <vector>

#if defined(__unix__) || defined(__APPLE__)
#include <unistd.h>
#endif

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

struct CpuSample {
    int cpu_id = -1;
    long max_freq_khz = 0;
    int capacity = 0;
    int implementer = -1;
    int part = -1;

    bool has_midr() const { return implementer >= 0 && part >= 0; }
};

struct CpuClusterInfo {
    TopologyKind kind = TopologyKind::UNIFORM;
    // CPUs preferred for single-token decode and ngram-mod draft verification,
    // ordered descending by performance (capacity -> max_freq -> cpu_id).
    std::vector<int> decode_cpus;
    // CPUs eligible for batched prompt prefill, ordered descending by performance.
    std::vector<int> prefill_cpus;
    int32_t total_cpus = 1;
    int32_t recommended_decode_threads = 1;
    bool has_confirmed_little = false;
    bool is_two_cluster = false;
};

// Verified against Linux arch/arm64/include/asm/cputype.h and util-linux lscpu-arm.c.
inline bool is_known_little_core(int implementer, int part) {
    if (implementer == 0x41) { // ARM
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
    if (implementer == 0x51) { // Qualcomm Kryo Silver (efficiency clusters)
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
    if (implementer == 0x51) { // Qualcomm Kryo / Oryon
        switch (part) {
            case 0x001: // Qualcomm Oryon (Snapdragon 8 Elite)
            case 0x002: // Qualcomm Oryon-2 (util-linux lscpu-arm.c)
            case 0x201: // Kryo (1st-gen)
            case 0x205: // Kryo (1st-gen)
            case 0x211: // Kryo (1st-gen)
            case 0x800: // Kryo 2xx Gold
            case 0x802: // Kryo 385 Gold
            case 0x804: // Kryo 4xx Gold (e.g. Snapdragon 720G / RMX2170)
                return true;
            default:
                return false;
        }
    }
    if (implementer == 0x48) { // HiSilicon Kirin big cores
        switch (part) {
            case 0xd40: // Kirin Cortex-A76
            case 0xd41: // Kirin Cortex-A77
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

inline std::vector<int> parse_cpu_list(const std::string & content, int32_t max_cpus) {
    std::vector<int> ids;
    const int32_t cap = std::max<int32_t>(0, max_cpus);
    auto parse_nonneg = [](const std::string & s, int & dst) -> bool {
        std::size_t b = 0;
        while (b < s.size() && std::isspace(static_cast<unsigned char>(s[b]))) ++b;
        std::size_t e = s.size();
        while (e > b && std::isspace(static_cast<unsigned char>(s[e - 1]))) --e;
        if (b >= e) return false;
        for (std::size_t i = b; i < e; ++i) {
            if (!std::isdigit(static_cast<unsigned char>(s[i]))) return false;
        }
        try {
            dst = std::stoi(s.substr(b, e - b));
            return dst >= 0;
        } catch (...) {
            return false;
        }
    };

    std::size_t pos = 0;
    while (pos < content.size()) {
        std::size_t comma = content.find(',', pos);
        if (comma == std::string::npos) comma = content.size();
        std::string token = content.substr(pos, comma - pos);
        pos = comma + 1;

        std::size_t dash = token.find('-');
        if (dash == std::string::npos) {
            int id = -1;
            if (parse_nonneg(token, id) && id < cap) {
                ids.push_back(id);
            }
        } else {
            int start = -1;
            int end = -1;
            if (parse_nonneg(token.substr(0, dash), start) &&
                parse_nonneg(token.substr(dash + 1), end) &&
                start <= end) {
                const int hi = std::min(end, cap - 1);
                for (int id = start; id <= hi; ++id) {
                    ids.push_back(id);
                }
            }
        }
    }
    std::sort(ids.begin(), ids.end());
    ids.erase(std::unique(ids.begin(), ids.end()), ids.end());
    return ids;
}

inline std::unordered_map<int, CpuMidr> parse_cpuinfo_midrs(const std::string & content, int32_t max_cpus) {
    std::unordered_map<int, CpuMidr> out;
    const int32_t cap = std::max<int32_t>(0, max_cpus);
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
                out[current_cpu].implementer = parsed;
            } else if (key == "cpu part" && parse_int(val, parsed)) {
                out[current_cpu].part = parsed;
            }
        }
    }
    return out;
}

// Keep in exact sync with Java CpuTopology.classifyTopology.
inline CpuClusterInfo classify_topology(const std::vector<CpuSample> & raw_cpus) {
    CpuClusterInfo info;
    std::vector<CpuSample> cpus;
    cpus.reserve(raw_cpus.size());
    for (const auto & s : raw_cpus) {
        if (s.cpu_id >= 0) cpus.push_back(s);
    }
    const int32_t n = static_cast<int32_t>(std::max<size_t>(1, cpus.size()));
    info.total_cpus = n;
    info.recommended_decode_threads = clamp_threads(pocket_pal_threads(n), n);
    if (cpus.empty()) {
        return info;
    }

    auto sort_indices_desc_perf = [&](std::vector<int> & idxs) {
        std::sort(idxs.begin(), idxs.end(), [&](int a, int b) {
            if (cpus[a].capacity != cpus[b].capacity) return cpus[a].capacity > cpus[b].capacity;
            if (cpus[a].max_freq_khz != cpus[b].max_freq_khz) return cpus[a].max_freq_khz > cpus[b].max_freq_khz;
            return cpus[a].cpu_id > cpus[b].cpu_id;
        });
    };

    auto to_cpu_ids_desc = [&](std::vector<int> idxs) {
        sort_indices_desc_perf(idxs);
        std::vector<int> ids;
        ids.reserve(idxs.size());
        for (int idx : idxs) ids.push_back(cpus[idx].cpu_id);
        return ids;
    };

    std::map<long, std::vector<int>> by_freq;
    for (int i = 0; i < static_cast<int>(cpus.size()); ++i) {
        if (cpus[i].max_freq_khz > 0) {
            by_freq[cpus[i].max_freq_khz].push_back(i);
        }
    }

    auto fill_all_big = [&]() {
        info.kind = TopologyKind::ALL_BIG;
        std::vector<int> all_idxs;
        all_idxs.reserve(cpus.size());
        for (int i = 0; i < static_cast<int>(cpus.size()); ++i) all_idxs.push_back(i);
        info.prefill_cpus = to_cpu_ids_desc(all_idxs);
        if (by_freq.size() >= 3) {
            std::vector<int> top_idxs;
            auto it = by_freq.rbegin();
            top_idxs.insert(top_idxs.end(), it->second.begin(), it->second.end());
            ++it;
            top_idxs.insert(top_idxs.end(), it->second.begin(), it->second.end());
            info.decode_cpus = to_cpu_ids_desc(std::move(top_idxs));
            info.recommended_decode_threads = clamp_threads(
                    static_cast<int32_t>(info.decode_cpus.size()), n);
        } else {
            info.decode_cpus = info.prefill_cpus;
            info.recommended_decode_threads = clamp_threads(pocket_pal_threads(n), n);
        }
    };

    auto fill_mixed = [&](std::vector<int> perf_idxs, bool confirmed_little) {
        info.kind = TopologyKind::MIXED;
        info.has_confirmed_little = confirmed_little;
        info.decode_cpus = to_cpu_ids_desc(perf_idxs);
        info.prefill_cpus = info.decode_cpus;
        info.is_two_cluster = (by_freq.size() == 2);
        info.recommended_decode_threads = clamp_threads(
                static_cast<int32_t>(info.decode_cpus.size()), n);
    };

    // Tier A: ARM/Qualcomm/HiSilicon/Samsung MIDR per CPU (tolerates offline CPU gaps).
    bool has_unrecognized_midrs = false;
    {
        int valid_midrs = 0;
        int perf_midrs = 0;
        int little_midrs = 0;
        // Track frequency/capacity -> class (-1 = little, +1 = non-little, 0 = ambiguous).
        std::unordered_map<long, int> freq_class;
        std::unordered_map<int, int> cap_class;
        auto record_hint = [](auto & map, auto key, int cls) {
            if (key <= 0) return;
            auto it = map.find(key);
            if (it == map.end()) map[key] = cls;
            else if (it->second != cls) it->second = 0;
        };

        for (const auto & c : cpus) {
            if (!c.has_midr()) continue;
            ++valid_midrs;
            if (is_known_little_core(c.implementer, c.part)) {
                ++little_midrs;
                record_hint(freq_class, c.max_freq_khz, -1);
                record_hint(cap_class, c.capacity, -1);
            } else {
                if (is_known_perf_core(c.implementer, c.part)) {
                    ++perf_midrs;
                }
                record_hint(freq_class, c.max_freq_khz, +1);
                record_hint(cap_class, c.capacity, +1);
            }
        }

        has_unrecognized_midrs = (valid_midrs > 0 && perf_midrs == 0 && little_midrs == 0);
        if (valid_midrs > 0 && (perf_midrs > 0 || little_midrs > 0)) {
            std::vector<int> non_little_idxs;
            int total_little = 0;
            for (int i = 0; i < static_cast<int>(cpus.size()); ++i) {
                const auto & c = cpus[i];
                if (c.has_midr()) {
                    if (is_known_little_core(c.implementer, c.part)) {
                        ++total_little;
                    } else {
                        non_little_idxs.push_back(i);
                    }
                } else {
                    // Offline CPU omitted from /proc/cpuinfo: infer class from sibling freq/cap if unambiguous.
                    int inferred = 0;
                    if (c.max_freq_khz > 0) {
                        auto it = freq_class.find(c.max_freq_khz);
                        if (it != freq_class.end()) inferred = it->second;
                    }
                    if (inferred == 0 && c.capacity > 0) {
                        auto it = cap_class.find(c.capacity);
                        if (it != cap_class.end()) inferred = it->second;
                    }
                    if (inferred < 0) ++total_little;
                    else if (inferred > 0) non_little_idxs.push_back(i);
                }
            }
            if (total_little > 0 && !non_little_idxs.empty()) {
                fill_mixed(std::move(non_little_idxs), /*confirmed_little=*/true);
                return info;
            }
            if (total_little == 0 && perf_midrs == valid_midrs) {
                fill_all_big();
                return info;
            }
            // All recognized cores are little (e.g. 8×A53): fall through to Tier B/C/UNIFORM.
        }
    }

    // Tier B: Linux EAS cpu_capacity (0..1024, Android 10+).
    {
        int valid_caps = 0;
        int max_cap = 0;
        int min_cap = 0;
        for (const auto & c : cpus) {
            if (c.capacity > 0) {
                ++valid_caps;
                if (max_cap == 0 || c.capacity > max_cap) max_cap = c.capacity;
                if (min_cap == 0 || c.capacity < min_cap) min_cap = c.capacity;
            }
        }
        if (valid_caps >= 2 && max_cap > 0) {
            std::vector<int> perf_idxs;
            int little_caps = 0;
            for (int i = 0; i < static_cast<int>(cpus.size()); ++i) {
                if (cpus[i].capacity <= 0) continue;
                if (cpus[i].capacity * 2 >= max_cap) {
                    perf_idxs.push_back(i);
                } else {
                    ++little_caps;
                }
            }
            if (little_caps > 0 && !perf_idxs.empty()) {
                fill_mixed(std::move(perf_idxs), /*confirmed_little=*/true);
                return info;
            }
            if (little_caps == 0 && static_cast<int>(perf_idxs.size()) == valid_caps &&
                (by_freq.size() >= 2 || min_cap < max_cap)) {
                fill_all_big();
                return info;
            }
        }
    }

    // Tier C: Frequency-cluster fallback when MIDR and cpu_capacity are unavailable.
    // Skip narrowing when MIDRs were readable but unrecognized (e.g. a future SoC) so a
    // 2+6 all-big CPU without cpu_capacity falls back to UNIFORM (80%/max-6) rather than 2/2.
    if (!has_unrecognized_midrs && by_freq.size() >= 2) {
        std::vector<int> fast_idxs;
        auto it = by_freq.rbegin();
        fast_idxs.insert(fast_idxs.end(), it->second.begin(), it->second.end());
        if (by_freq.size() >= 3) {
            ++it;
            fast_idxs.insert(fast_idxs.end(), it->second.begin(), it->second.end());
        }
        fill_mixed(std::move(fast_idxs), /*confirmed_little=*/false);
        return info;
    }

    return info;
}

inline int32_t choose_batch_threads(const CpuClusterInfo & topo, int32_t decode_threads, int32_t total_cpus) {
    const int32_t hw = std::max<int32_t>(1, total_cpus);
    const int32_t clamped_decode = std::clamp(decode_threads, 1, hw);
    if (clamped_decode <= 1) return 1;

    if (topo.kind == TopologyKind::MIXED && !topo.prefill_cpus.empty()) {
        const int32_t fast_cores = static_cast<int32_t>(topo.prefill_cpus.size());
        if (topo.has_confirmed_little && fast_cores < hw) {
            // Tier A/B confirmed real little cores: keep prefill strictly on perf cores so
            // slow little cores never stall ggml_barrier syncs (and leave little cores for UI/OS).
            const int32_t target = std::min<int32_t>(kMaxThreads, fast_cores);
            return std::clamp(std::max(clamped_decode, target), 1, hw);
        }
        if (topo.is_two_cluster && fast_cores >= 1 && fast_cores <= 2 && fast_cores < hw) {
            return std::clamp(std::max(clamped_decode, fast_cores), 1, hw);
        }
    }

    // ALL_BIG, UNIFORM, and Tier C multi-cluster fallback retain ADR 0001 §4's 80%/max-6
    // headroom rule (leaving 2 cores free for Android UI/system_server) while honoring explicit
    // higher user thread overrides.
    const int32_t recommended = hw <= 4 ? hw : std::min<int32_t>(6, std::max<int32_t>(1, (hw * 4) / 5));
    return std::clamp(std::max(clamped_decode, recommended), 1, hw);
}

// Returns the exact top-nth fastest CPU IDs to pin with strict_cpu=true, or empty when unpinned.
// Because preferred/fallback lists are sorted descending by performance, selecting [0..nth-1]
// guarantees Prime/Big cores are always chosen first even when nth < mask.size().
// Note: live topology is cached once per process, so later hotplug transitions are not re-probed;
// if a pinned perf core is offline, sched_setaffinity fails cleanly and ggml runs that thread unpinned.
inline std::vector<int> select_pinned_cpus(const CpuClusterInfo & topo, int32_t nth, bool is_batch) {
    if (nth <= 0) return {};
    const std::vector<int> & preferred = is_batch ? topo.prefill_cpus : topo.decode_cpus;
    const std::vector<int> * source = nullptr;
    if (static_cast<int32_t>(preferred.size()) >= nth) {
        source = &preferred;
    } else if (!is_batch && static_cast<int32_t>(topo.prefill_cpus.size()) >= nth) {
        source = &topo.prefill_cpus;
    }
    if (!source) return {};
    return std::vector<int>(source->begin(), source->begin() + nth);
}

inline int32_t configured_cpu_count(unsigned fallback_hw) {
#if defined(_SC_NPROCESSORS_CONF)
    long conf = sysconf(_SC_NPROCESSORS_CONF);
    if (conf > 0) return static_cast<int32_t>(conf);
#endif
    return static_cast<int32_t>(std::max(1u, fallback_hw));
}

inline std::vector<int> read_possible_cpu_ids(int32_t fallback_count, int32_t max_cpus) {
    const int32_t cap = std::max<int32_t>(1, max_cpus);
    const char * paths[] = {
        "/sys/devices/system/cpu/possible",
        "/sys/devices/system/cpu/present",
    };
    for (const char * p : paths) {
        std::ifstream f(p);
        if (!f) continue;
        std::string line;
        if (std::getline(f, line)) {
            auto parsed = parse_cpu_list(line, cap);
            if (!parsed.empty()) return parsed;
        }
    }
    const int32_t count = std::min(std::max<int32_t>(1, fallback_count), cap);
    std::vector<int> ids;
    ids.reserve(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) ids.push_back(i);
    return ids;
}

inline CpuClusterInfo detect_cpu_clusters(unsigned fallback_hw, unsigned max_cpus) {
    const int32_t cap = static_cast<int32_t>(std::max(1u, max_cpus));
    const auto cpu_ids = read_possible_cpu_ids(configured_cpu_count(fallback_hw), cap);
    std::unordered_map<int, CpuMidr> midrs;
    {
        std::ifstream cpuinfo("/proc/cpuinfo");
        if (cpuinfo) {
            std::string content((std::istreambuf_iterator<char>(cpuinfo)),
                                std::istreambuf_iterator<char>());
            midrs = parse_cpuinfo_midrs(content, cap);
        }
    }

    std::vector<CpuSample> samples;
    samples.reserve(cpu_ids.size());
    for (int id : cpu_ids) {
        CpuSample s;
        s.cpu_id = id;
        {
            std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(id) + "/cpufreq/cpuinfo_max_freq");
            long freq = 0;
            if (f >> freq && freq > 0) s.max_freq_khz = freq;
        }
        {
            std::ifstream c("/sys/devices/system/cpu/cpu" + std::to_string(id) + "/cpu_capacity");
            int capacity = 0;
            if (c >> capacity && capacity > 0) s.capacity = capacity;
        }
        auto it = midrs.find(id);
        if (it != midrs.end() && it->second.valid()) {
            s.implementer = it->second.implementer;
            s.part = it->second.part;
        }
        samples.push_back(s);
    }
    return classify_topology(samples);
}

inline std::string format_topology_tag(const CpuClusterInfo & topo) {
    const int32_t hw = std::max<int32_t>(1, topo.total_cpus);
    const int32_t dec = topo.recommended_decode_threads;
    const int32_t pp = choose_batch_threads(topo, dec, hw);
    if (topo.kind == TopologyKind::ALL_BIG) {
        return "allbig:" + std::to_string(topo.prefill_cpus.size()) + "/" + std::to_string(hw)
                + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
    }
    if (topo.kind == TopologyKind::MIXED && !topo.prefill_cpus.empty()) {
        return std::string(topo.is_two_cluster ? "2cl:" : "mixed:")
                + std::to_string(topo.prefill_cpus.size()) + "/" + std::to_string(hw)
                + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
    }
    return "uniform:" + std::to_string(hw)
            + "(dec=" + std::to_string(dec) + ",pp=" + std::to_string(pp) + ")";
}

} // namespace hanami::topo
