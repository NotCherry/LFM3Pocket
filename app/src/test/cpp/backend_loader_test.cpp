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

    // 7. KleidiAI runtime status is separated from hardware SME capability (honoring AT_HWCAP & GGML_KLEIDIAI_SME=0).
    {
        // Dimensity 9500 / Arm C1 (SME2): i8mm KleidiAI + separate hw_sme=sme2.
        LoadedCpuBackendInfo sme2;
        sme2.available = true;
        sme2.variant_tag = "android_armv8.6_1";
        sme2.hwcap_probed = true;
        sme2.has_dotprod = true;
        sme2.has_i8mm = true;
        sme2.has_sme = true;
        sme2.has_sme2 = true;
        if (format_kleidiai_status(sme2, true) != "kleidiai=active(i8mm)") {
            fail("expected kleidiai=active(i8mm) for SME2 SoC (SME reported separately)");
        }
        if (format_hw_sme_status(sme2) != "hw_sme=sme2") {
            fail("expected hw_sme=sme2 when has_sme && has_sme2");
        }
        sme2.kleidiai_sme_disabled_by_env = true;
        if (format_hw_sme_status(sme2) != "hw_sme=sme2(disabled-by-env)") {
            fail("expected hw_sme=sme2(disabled-by-env) when GGML_KLEIDIAI_SME=0");
        }

        // Snapdragon 8 Elite Gen 5 (base SME without SME2): Q4_K does NOT use SME, only Q8_0/F32.
        LoadedCpuBackendInfo sme;
        sme.available = true;
        sme.variant_tag = "android_armv8.6_1";
        sme.hwcap_probed = true;
        sme.has_dotprod = true;
        sme.has_i8mm = true;
        sme.has_sme = true;
        sme.has_sme2 = false;
        if (format_kleidiai_status(sme, true) != "kleidiai=active(i8mm)") {
            fail("expected kleidiai=active(i8mm) on base-SME SoC");
        }
        if (format_hw_sme_status(sme) != "hw_sme=sme(q8+f32-only)") {
            fail("expected hw_sme=sme(q8+f32-only) on base-SME SoC without SME2");
        }
        sme.kleidiai_sme_disabled_by_env = true;
        if (format_hw_sme_status(sme) != "hw_sme=sme(disabled-by-env)") {
            fail("expected hw_sme=sme(disabled-by-env) when GGML_KLEIDIAI_SME=0");
        }

        // Non-8.6_1 variant with synthetic has_sme=true still reports its real KleidiAI tier cleanly.
        LoadedCpuBackendInfo dotprod_with_sme;
        dotprod_with_sme.available = true;
        dotprod_with_sme.variant_tag = "android_armv8.2_2";
        dotprod_with_sme.hwcap_probed = true;
        dotprod_with_sme.has_dotprod = true;
        dotprod_with_sme.has_i8mm = false;
        dotprod_with_sme.has_sme = true;
        if (format_kleidiai_status(dotprod_with_sme, true) != "kleidiai=active(dotprod)") {
            fail("expected kleidiai=active(dotprod) for 8.2_2 even when has_sme=true");
        }
        if (format_hw_sme_status(dotprod_with_sme) != "hw_sme=sme(q8+f32-only)") {
            fail("expected hw_sme=sme(q8+f32-only) for 8.2_2 with has_sme=true");
        }

        // Hypothetical asimddp-without-asimdhp CPU falling back to android_armv8.0_1:
        // KleidiAI in b12927 uses runtime AT_HWCAP and still activates DOTPROD.
        LoadedCpuBackendInfo v80_with_dotprod;
        v80_with_dotprod.available = true;
        v80_with_dotprod.variant_tag = "android_armv8.0_1";
        v80_with_dotprod.hwcap_probed = true;
        v80_with_dotprod.has_dotprod = true;
        if (format_kleidiai_status(v80_with_dotprod, true) != "kleidiai=active(dotprod)") {
            fail("expected kleidiai=active(dotprod) when AT_HWCAP advertises dotprod on 8.0_1");
        }

        // True legacy ARMv8.0 device (no dotprod, no i8mm): KleidiAI stays inactive.
        LoadedCpuBackendInfo v80;
        v80.available = true;
        v80.variant_tag = "android_armv8.0_1";
        v80.hwcap_probed = true;
        if (format_kleidiai_status(v80, true) != "kleidiai=compiled(inactive:armv8.0)") {
            fail("expected kleidiai=compiled(inactive:armv8.0) for true ARMv8.0");
        }
        if (format_hw_sme_status(v80) != "hw_sme=none") {
            fail("expected hw_sme=none when has_sme=false");
        }

        // Defensive: sme2 without base sme should report hw_sme=none (matching kleidiai.cpp).
        LoadedCpuBackendInfo i8mm;
        i8mm.available = true;
        i8mm.variant_tag = "android_armv8.6_1";
        i8mm.has_sme = false;
        i8mm.has_sme2 = true;
        if (format_kleidiai_status(i8mm, true) != "kleidiai=active(i8mm)") {
            fail("expected kleidiai=active(i8mm) fallback when hwcap_probed=false");
        }
        if (format_hw_sme_status(i8mm) != "hw_sme=none") {
            fail("expected hw_sme=none when has_sme=false even if has_sme2=true");
        }
        if (format_kleidiai_status(i8mm, false) != "kleidiai=off") {
            fail("expected kleidiai=off when not compiled");
        }

        // Env kill-switch parser checks.
        if (!is_kleidiai_sme_env_disabled("0") || !is_kleidiai_sme_env_disabled("00") ||
            is_kleidiai_sme_env_disabled("1") || is_kleidiai_sme_env_disabled("2") ||
            is_kleidiai_sme_env_disabled("") || is_kleidiai_sme_env_disabled(nullptr) ||
            is_kleidiai_sme_env_disabled("0abc")) {
            fail("is_kleidiai_sme_env_disabled parsing mismatch");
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
    std::cout << "C++ backend_loader_test: ladder, dir-extract, Vulkan optional, KleidiAI/SME status, and fallback checks PASSED\n";
    return 0;
}
