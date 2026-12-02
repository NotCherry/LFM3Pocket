#include "cpu_topology.h"

#include <cstdlib>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

using namespace hanami::topo;

namespace {

std::vector<std::string> split(const std::string & s, char delim) {
    std::vector<std::string> out;
    std::size_t pos = 0;
    while (pos <= s.size()) {
        std::size_t next = s.find(delim, pos);
        if (next == std::string::npos) {
            out.push_back(s.substr(pos));
            break;
        }
        out.push_back(s.substr(pos, next - pos));
        pos = next + 1;
    }
    return out;
}

std::string kind_name(TopologyKind k) {
    switch (k) {
        case TopologyKind::ALL_BIG: return "ALL_BIG";
        case TopologyKind::MIXED: return "MIXED";
        case TopologyKind::UNIFORM: return "UNIFORM";
    }
    return "UNKNOWN";
}

std::string format_ids(const std::vector<int> & ids) {
    if (ids.empty()) return "none";
    std::string out;
    for (std::size_t i = 0; i < ids.size(); ++i) {
        if (i > 0) out += ',';
        out += std::to_string(ids[i]);
    }
    return out;
}

void fail(const std::string & msg) {
    std::cerr << "FAIL: " << msg << "\n";
    std::exit(1);
}

void test_parsers() {
    auto list = parse_cpu_list("0-3,5,7-8\n", 16);
    if (list != (std::vector<int>{0, 1, 2, 3, 5, 7, 8})) {
        fail("parse_cpu_list failed: got " + format_ids(list));
    }
    auto capped = parse_cpu_list("0-15", 8);
    if (capped != (std::vector<int>{0, 1, 2, 3, 4, 5, 6, 7})) {
        fail("parse_cpu_list cap failed: got " + format_ids(capped));
    }

    // /proc/cpuinfo with cpu2 offline (gap in processor numbering) and out-of-range processor 99.
    const std::string cpuinfo =
            "processor\t: 0\nCPU implementer\t: 0x51\nCPU part\t: 0x805\n\n"
            "processor\t: 1\nCPU implementer\t: 0x51\nCPU part\t: 0x805\n\n"
            "processor\t: 6\nCPU implementer\t: 0x51\nCPU part\t: 0x804\n\n"
            "processor\t: 7\nCPU implementer\t: 0x51\nCPU part\t: 0x804\n\n"
            "processor\t: 99\nCPU implementer\t: 0x41\nCPU part\t: 0xd85\n";
    auto midrs = parse_cpuinfo_midrs(cpuinfo, 16);
    if (midrs.size() != 4 || midrs.count(2) != 0 || midrs.count(99) != 0) {
        fail("parse_cpuinfo_midrs gap/bounds handling failed");
    }
    if (midrs[0].implementer != 0x51 || midrs[0].part != 0x805 ||
        midrs[7].implementer != 0x51 || midrs[7].part != 0x804) {
        fail("parse_cpuinfo_midrs values mismatch");
    }

    // Verify corrected C1 & A720AE MIDR classifications directly.
    if (!is_known_little_core(0x41, 0xd8a) || is_known_perf_core(0x41, 0xd8a)) {
        fail("0xd8a (C1-Nano) must be little");
    }
    if (!is_known_perf_core(0x41, 0xd89) || is_known_little_core(0x41, 0xd89)) {
        fail("0xd89 (Cortex-A720AE) must be perf");
    }
    if (!is_known_perf_core(0x41, 0xd8c) || !is_known_perf_core(0x41, 0xd90)) {
        fail("0xd8c (C1-Ultra) and 0xd90 (C1-Premium) must be perf");
    }
    if (!is_known_perf_core(0x51, 0x002) || is_known_little_core(0x51, 0x002)) {
        fail("0x51/0x002 (Qualcomm Oryon-2) must be perf");
    }
    if (is_known_perf_core(0x51, 0x999) || is_known_little_core(0x51, 0x999)) {
        fail("unallocated Qualcomm 0x999 must not be classified");
    }
}

void test_shared_vectors(const std::string & path) {
    std::ifstream in(path);
    if (!in) {
        fail("cannot open shared parity vectors file: " + path);
    }
    std::string line;
    int checked = 0;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty() || line[0] == '#') continue;
        auto cols = split(line, '\t');
        if (cols.size() != 8) {
            fail("malformed TSV line (" + std::to_string(cols.size()) + " cols): " + line);
        }
        const std::string & name = cols[0];
        std::vector<CpuSample> cpus;
        for (const auto & item : split(cols[1], ',')) {
            auto parts = split(item, ':');
            if (parts.size() != 5) fail("malformed cpu spec in " + name + ": " + item);
            CpuSample s;
            s.cpu_id = std::stoi(parts[0], nullptr, 0);
            s.max_freq_khz = std::stol(parts[1], nullptr, 0);
            s.capacity = std::stoi(parts[2], nullptr, 0);
            s.implementer = std::stoi(parts[3], nullptr, 0);
            s.part = std::stoi(parts[4], nullptr, 0);
            cpus.push_back(s);
        }
        const int32_t req_decode = std::stoi(cols[2]);
        const std::string & exp_kind = cols[3];
        const int32_t exp_rec_decode = std::stoi(cols[4]);
        const int32_t exp_rec_batch = std::stoi(cols[5]);
        const std::string & exp_pin_decode = cols[6];
        const std::string & exp_pin_batch = cols[7];

        const CpuClusterInfo info = classify_topology(cpus);
        const int32_t use_decode = req_decode > 0 ? req_decode : info.recommended_decode_threads;
        const int32_t got_batch = choose_batch_threads(info, use_decode, info.total_cpus);
        const std::string got_pin_dec = format_ids(select_pinned_cpus(info, use_decode, false));
        const std::string got_pin_pp = format_ids(select_pinned_cpus(info, got_batch, true));

        if (kind_name(info.kind) != exp_kind) {
            fail(name + ": kind expected " + exp_kind + " got " + kind_name(info.kind));
        }
        if (info.recommended_decode_threads != exp_rec_decode) {
            fail(name + ": rec_decode expected " + std::to_string(exp_rec_decode)
                 + " got " + std::to_string(info.recommended_decode_threads));
        }
        if (got_batch != exp_rec_batch) {
            fail(name + ": rec_batch expected " + std::to_string(exp_rec_batch)
                 + " got " + std::to_string(got_batch));
        }
        if (got_pin_dec != exp_pin_decode) {
            fail(name + ": pin_decode expected " + exp_pin_decode + " got " + got_pin_dec);
        }
        if (got_pin_pp != exp_pin_batch) {
            fail(name + ": pin_batch expected " + exp_pin_batch + " got " + got_pin_pp);
        }
        ++checked;
    }
    if (checked < 15) {
        fail("too few shared parity vectors executed: " + std::to_string(checked));
    }
    std::cout << "C++ cpu_topology_test: " << checked << " shared parity vectors + parser checks PASSED\n";
}

} // namespace

int main(int argc, char ** argv) {
    const std::string vectors = (argc > 1)
            ? argv[1]
            : "app/src/test/resources/cpu_topology_parity_vectors.tsv";
    test_parsers();
    test_shared_vectors(vectors);
    return 0;
}
