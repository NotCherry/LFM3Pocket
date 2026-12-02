#define HANAMI_BACKEND_LOADER_HOST_TEST 1
#include "backend_loader.h"

#include <cstdlib>
#include <iostream>
#include <string>
#include <vector>

using namespace hanami::backend;

namespace {

void fail(const std::string & msg) {
    std::cerr << "FAIL: " << msg << "\n";
    std::exit(1);
}

void test_ladder_excludes_sve2_and_preserves_order() {
    if (kArm64CpuVariantCount != 3) {
        fail("expected exactly 3 curated ARM64 variants");
    }
    if (std::string(kArm64CpuVariantLadder[0].tag) != "android_armv8.6_1" ||
        std::string(kArm64CpuVariantLadder[1].tag) != "android_armv8.2_2" ||
        std::string(kArm64CpuVariantLadder[2].tag) != "android_armv8.0_1") {
        fail("unexpected ARM64 variant priority order");
    }
    for (std::size_t i = 0; i < kArm64CpuVariantCount; ++i) {
        const std::string tag = kArm64CpuVariantLadder[i].tag;
        const std::string soname = kArm64CpuVariantLadder[i].soname;
        if (tag.find("armv9.0") != std::string::npos || soname.find("armv9.0") != std::string::npos) {
            fail("SVE2 variant android_armv9.0_1 must never be in the loader ladder (llama.cpp#29884)");
        }
    }
}

void test_extract_library_dir() {
    if (extract_library_dir("/data/app/~~abc/dev.notcherry.hanami/base.apk!/lib/arm64-v8a/liblfm3pocket.so") !=
        "/data/app/~~abc/dev.notcherry.hanami/base.apk!/lib/arm64-v8a/") {
        fail("extract_library_dir failed for extractNativeLibs=false APK path");
    }
    if (extract_library_dir("/data/app/dev.notcherry.hanami/lib/arm64/liblfm3pocket.so") !=
        "/data/app/dev.notcherry.hanami/lib/arm64/") {
        fail("extract_library_dir failed for extracted filesystem path");
    }
    if (!extract_library_dir("liblfm3pocket.so").empty()) {
        fail("extract_library_dir must return empty for bare filename");
    }
}

void test_device_selection_scenarios() {
    // 1. POCO X8 Pro Max / SD 8 Elite / Tensor G3+: picks android_armv8.6_1 on first probe.
    {
        std::vector<std::string> probed;
        auto info = select_cpu_backend_from_ladder(
                [&](const char * p) {
                    probed.emplace_back(p);
                    return std::string(p) == "libggml-cpu-android_armv8.6_1.so";
                },
                "/data/app/base.apk!/lib/arm64-v8a/");
        if (!info.available || !info.dynamic_loaded || info.used_dir_fallback ||
            info.variant_tag != "android_armv8.6_1" || probed.size() != 1) {
            fail("i8mm device should load android_armv8.6_1 on first bare-soname probe");
        }
    }

    // 2. RMX2170 (SD 720G, fp16+dotprod, no i8mm): rejects 8.6_1, loads 8.2_2.
    {
        std::vector<std::string> probed;
        auto info = select_cpu_backend_from_ladder(
                [&](const char * p) {
                    probed.emplace_back(p);
                    return std::string(p) == "libggml-cpu-android_armv8.2_2.so";
                },
                "/data/app/base.apk!/lib/arm64-v8a/");
        if (!info.available || info.used_dir_fallback ||
            info.variant_tag != "android_armv8.2_2" || probed.size() != 2) {
            fail("ARMv8.2 device should fall through 8.6_1 to android_armv8.2_2");
        }
    }

    // 3. Legacy Nokia / Cortex-A53/A73 (ARMv8.0-A): rejects 8.6_1 and 8.2_2, loads 8.0_1.
    {
        std::vector<std::string> probed;
        auto info = select_cpu_backend_from_ladder(
                [&](const char * p) {
                    probed.emplace_back(p);
                    return std::string(p) == "libggml-cpu-android_armv8.0_1.so";
                },
                "/data/app/base.apk!/lib/arm64-v8a/");
        if (!info.available || info.used_dir_fallback ||
            info.variant_tag != "android_armv8.0_1" || probed.size() != 3) {
            fail("Legacy ARMv8.0 device should fall back to android_armv8.0_1");
        }
    }

    // 4. OEM linker namespace quirk where bare soname fails: falls back to dir_prefix + soname.
    {
        std::vector<std::string> probed;
        const std::string dir = "/data/app/base.apk!/lib/arm64-v8a/";
        auto info = select_cpu_backend_from_ladder(
                [&](const char * p) {
                    probed.emplace_back(p);
                    return std::string(p) == dir + "libggml-cpu-android_armv8.6_1.so";
                },
                dir);
        if (!info.available || !info.used_dir_fallback ||
            info.variant_tag != "android_armv8.6_1" || probed.size() != 4) {
            fail("dir_prefix fallback should retry priority ladder when bare sonames fail");
        }
    }

    // 5. Total load failure returns available=false with dir_prefix and last_error diagnostics.
    {
        auto info = select_cpu_backend_from_ladder(
                [](const char *) { return false; },
                "/data/app/base.apk!/lib/arm64-v8a/",
                []() { return std::string("dlopen failed: synthetic"); });
        if (info.available || info.dynamic_loaded ||
            info.dir_prefix != "/data/app/base.apk!/lib/arm64-v8a/" ||
            info.last_error != "dlopen failed: synthetic") {
            fail("total probe failure must report available=false with dir_prefix and last_error");
        }
    }

    // 6. Optional Vulkan plugin loader (HANAMI_GGML_VULKAN + GGML_BACKEND_DL): bare soname, dir fallback, silent miss.
    {
        if (!probe_optional_backend(
                [](const char * p) { return std::string(p) == "libggml-vulkan.so"; },
                "libggml-vulkan.so",
                "/data/app/base.apk!/lib/arm64-v8a/")) {
            fail("probe_optional_backend should load bare soname");
        }
        if (!probe_optional_backend(
                [](const char * p) { return std::string(p) == "/lib/arm64/libggml-vulkan.so"; },
                "libggml-vulkan.so",
                "/lib/arm64/")) {
            fail("probe_optional_backend should fall back to dir_prefix");
        }
        if (probe_optional_backend(
                [](const char *) { return false; },
                "libggml-vulkan.so",
                "/lib/arm64/")) {
            fail("probe_optional_backend must return false cleanly when absent");
        }
    }

    // 7. KleidiAI runtime status formatting covers SME2/SME/i8mm/dotprod and avoids misleading ON on ARMv8.0.
    {
        LoadedCpuBackendInfo sme2;
        sme2.available = true;
        sme2.variant_tag = "android_armv8.6_1";
        sme2.has_sme = true;
        sme2.has_sme2 = true;
        if (format_kleidiai_status(sme2, true) != "kleidiai=active(sme2)") {
            fail("expected kleidiai=active(sme2) when has_sme && has_sme2");
        }

        LoadedCpuBackendInfo sme;
        sme.available = true;
        sme.variant_tag = "android_armv8.6_1";
        sme.has_sme = true;
        sme.has_sme2 = false;
        if (format_kleidiai_status(sme, true) != "kleidiai=active(sme)") {
            fail("expected kleidiai=active(sme) for base-SME SoCs like Snapdragon 8 Elite Gen 5");
        }

        LoadedCpuBackendInfo i8mm;
        i8mm.available = true;
        i8mm.variant_tag = "android_armv8.6_1";
        // Defensive: sme2 without base sme should fall back to i8mm (matching kleidiai.cpp).
        i8mm.has_sme = false;
        i8mm.has_sme2 = true;
        if (format_kleidiai_status(i8mm, true) != "kleidiai=active(i8mm)") {
            fail("expected kleidiai=active(i8mm) for android_armv8.6_1 without base SME");
        }
        if (format_kleidiai_status(i8mm, false) != "kleidiai=off") {
            fail("expected kleidiai=off when not compiled");
        }

        LoadedCpuBackendInfo dotprod;
        dotprod.available = true;
        dotprod.variant_tag = "android_armv8.2_2";
        if (format_kleidiai_status(dotprod, true) != "kleidiai=active(dotprod)") {
            fail("expected kleidiai=active(dotprod) for android_armv8.2_2");
        }

        LoadedCpuBackendInfo v80;
        v80.available = true;
        v80.variant_tag = "android_armv8.0_1";
        if (format_kleidiai_status(v80, true) != "kleidiai=compiled(inactive:armv8.0)") {
            fail("expected kleidiai=compiled(inactive:armv8.0) for android_armv8.0_1");
        }

        LoadedCpuBackendInfo unavail;
        unavail.available = false;
        unavail.has_sme = true;
        unavail.has_sme2 = true;
        if (format_kleidiai_status(unavail, true) != "kleidiai=compiled(unavailable)") {
            fail("expected kleidiai=compiled(unavailable) when backend unavailable");
        }
    }
}

} // namespace

int main() {
    test_ladder_excludes_sve2_and_preserves_order();
    test_extract_library_dir();
    test_device_selection_scenarios();
    std::cout << "C++ backend_loader_test: ladder, dir-extract, Vulkan optional, KleidiAI status, and fallback checks PASSED\n";
    return 0;
}
