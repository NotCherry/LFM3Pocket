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

    // 8. Vulkan Mali 32 KB shared-memory coopmat guard (#30006) & GPU status formatting.
    {
        // POCO X8 Pro Max (Immortalis-G925 MC11) and Pixel 9 (Mali-G715): 0x13B5 + 32 KB -> disable coopmat.
        if (!should_disable_vk_coopmat(kVkVendorIdArm, 32768u)) {
            fail("Arm Mali/Immortalis with 32 KB shmem must disable coopmat (#30006)");
        }
        if (!should_disable_vk_coopmat(kVkVendorIdArm, 16384u)) {
            fail("Arm Mali with <=32 KB shmem must disable coopmat");
        }
        // Future Arm GPU with 64 KB shmem or unknown/zero shmem: do not force-disable.
        if (should_disable_vk_coopmat(kVkVendorIdArm, 65536u)) {
            fail("Arm GPU with 64 KB shmem should not disable coopmat");
        }
        if (should_disable_vk_coopmat(kVkVendorIdArm, 0u)) {
            fail("Unknown/zero shmem should not disable coopmat");
        }
        // Qualcomm Adreno (0x5143) and Samsung Xclipse / AMD (0x144D / 0x1002): leave coopmat enabled.
        if (should_disable_vk_coopmat(0x5143u, 32768u) ||
            should_disable_vk_coopmat(0x5143u, 65536u) ||
            should_disable_vk_coopmat(0x144Du, 65536u) ||
            should_disable_vk_coopmat(0x1002u, 65536u)) {
            fail("Non-Arm GPUs (Adreno/Xclipse/AMD) must keep coopmat enabled");
        }

        VulkanRuntimeInfo vk;
        if (format_gpu_offload_status(vk, false, false) != "gpu_offload=cpu-only") {
            fail("expected gpu_offload=cpu-only when Vulkan not compiled in");
        }
        vk.compiled_in = true;
        if (format_gpu_offload_status(vk, false, false) != "gpu_offload=vulkan-ready(off)") {
            fail("expected gpu_offload=vulkan-ready(off) before opt-in probe");
        }
        vk.probed = true;
        vk.last_error = "no-gpu-device";
        if (format_gpu_offload_status(vk, false, true) != "gpu_offload=vulkan-unavailable(no-gpu-device)") {
            fail("expected gpu_offload=vulkan-unavailable when probe/load failed");
        }
        vk.loaded = true;
        vk.gpu_name = "Mali-G925-Immortalis MC11";
        vk.coopmat_disabled = true;
        if (format_gpu_offload_status(vk, true, false) != "gpu_offload=vulkan(Mali-G925-Immortalis MC11,coopmat=off)") {
            fail("expected active Mali Vulkan status with coopmat=off");
        }
        if (format_gpu_offload_status(vk, false, true) != "gpu_offload=vulkan-fallback-cpu(Mali-G925-Immortalis MC11,coopmat=off)") {
            fail("expected fallback status when GPU model load retried on CPU");
        }
        if (format_gpu_offload_status(vk, false, false) != "gpu_offload=vulkan-loaded(cpu-mode,Mali-G925-Immortalis MC11,coopmat=off)") {
            fail("expected cpu-mode status when Vulkan loaded but current model is CPU");
        }
        vk.gpu_name = "Adreno (TM) 830";
        vk.coopmat_disabled = false;
        if (format_gpu_offload_status(vk, true, false) != "gpu_offload=vulkan(Adreno (TM) 830)") {
            fail("expected Adreno Vulkan status without coopmat=off");
        }
        VulkanRuntimeInfo vk10;
        vk10.compiled_in = true;
        vk10.probed = true;
        vk10.loaded = false;
        vk10.last_error = "vulkan-1.1-required";
        if (format_gpu_offload_status(vk10, false, true) != "gpu_offload=vulkan-unavailable(vulkan-1.1-required)") {
            fail("expected vulkan-1.1-required diagnostic on Android 8-9 / Vulkan 1.0");
        }
    }

    // 9. Context-creation GPU->CPU reload fallback state machine.
    {
        int gpu_ctx_sentinel = 1;
        int cpu_ctx_sentinel = 2;

        // 9a. GPU context succeeds -> no CPU reload, stays GPU active.
        bool gpu_active = true;
        bool gpu_fallback = false;
        int reloads = 0;
        int * res = try_context_with_cpu_fallback<int *>(
                gpu_active, gpu_fallback,
                [&](bool use_gpu) -> int * { return use_gpu ? &gpu_ctx_sentinel : &cpu_ctx_sentinel; },
                [&]() -> bool { ++reloads; return true; });
        if (res != &gpu_ctx_sentinel || !gpu_active || gpu_fallback || reloads != 0) {
            fail("GPU context success must stay on GPU without reload");
        }

        // 9b. GPU context fails (OOM/driver error) -> reloads strictly on CPU and retries with use_gpu=false.
        gpu_active = true;
        gpu_fallback = false;
        reloads = 0;
        std::vector<bool> observed_use_gpu;
        res = try_context_with_cpu_fallback<int *>(
                gpu_active, gpu_fallback,
                [&](bool use_gpu) -> int * {
                    observed_use_gpu.push_back(use_gpu);
                    return use_gpu ? nullptr : &cpu_ctx_sentinel;
                },
                [&]() -> bool { ++reloads; return true; });
        if (res != &cpu_ctx_sentinel || gpu_active || !gpu_fallback || reloads != 1 ||
                observed_use_gpu.size() != 2 || !observed_use_gpu[0] || observed_use_gpu[1]) {
            fail("GPU context failure must reload CPU model and retry with use_gpu=false");
        }

        // 9c. Already CPU mode -> context failure must not trigger reload.
        gpu_active = false;
        gpu_fallback = false;
        reloads = 0;
        res = try_context_with_cpu_fallback<int *>(
                gpu_active, gpu_fallback,
                [&](bool) -> int * { return nullptr; },
                [&]() -> bool { ++reloads; return true; });
        if (res != nullptr || gpu_active || gpu_fallback || reloads != 0) {
            fail("CPU-only context failure must not trigger reload");
        }

        // 9d. GPU context fails AND CPU reload fails -> returns nullptr cleanly, marks fallback.
        gpu_active = true;
        gpu_fallback = false;
        reloads = 0;
        int ctx_calls = 0;
        res = try_context_with_cpu_fallback<int *>(
                gpu_active, gpu_fallback,
                [&](bool) -> int * { ++ctx_calls; return nullptr; },
                [&]() -> bool { ++reloads; return false; });
        if (res != nullptr || gpu_active || !gpu_fallback || reloads != 1 || ctx_calls != 1) {
            fail("Failed CPU reload must stop cleanly without a second context attempt");
        }
    }
}

void test_adreno_opencl_gate_and_status() {
    const std::string kFullExts =
            "cl_khr_fp16 cl_khr_subgroups cl_khr_subgroup_extended_types "
            "cl_khr_subgroup_shuffle cl_qcom_recordable_queues";
    const std::string kQcomShuffleExts =
            "cl_khr_fp16\tcl_khr_subgroups cl_khr_subgroup_extended_types cl_qcom_subgroup_shuffle";
    const std::string kVer30 = "OpenCL 3.0 QUALCOMM build: 0765.0";

    // Model number extraction checks.
    if (extract_adreno_model_number("QUALCOMM Adreno(TM) 750") != 750 ||
        extract_adreno_model_number("Adreno (TM) 810") != 810 ||
        extract_adreno_model_number("QUALCOMM Adreno(TM) 830") != 830 ||
        extract_adreno_model_number("QUALCOMM Adreno(TM) 840") != 840 ||
        extract_adreno_model_number("Adreno (TM) 618") != 618 ||
        extract_adreno_model_number("Adreno(TM) 740") != 740 ||
        extract_adreno_model_number("Mali-G925-Immortalis MC11") != 0 ||
        extract_adreno_model_number("Qualcomm(R) Adreno(TM) X1-85 GPU") != 0) {
        fail("extract_adreno_model_number mismatch");
    }

    // Exact extension token matching (including substring trap negative control).
    if (!has_opencl_extension_token(kFullExts, "cl_khr_fp16") ||
        !has_opencl_extension_token(kQcomShuffleExts, "cl_khr_subgroups") ||
        has_opencl_extension_token("cl_khr_subgroup_shuffle_relative", "cl_khr_subgroup_shuffle") ||
        has_opencl_extension_token("my_cl_khr_fp16", "cl_khr_fp16")) {
        fail("has_opencl_extension_token must match exact whitespace-delimited tokens only");
    }

    // Verified Android Adreno GPUs MUST pass.
    std::string reason;
    for (const char * name : {
            "QUALCOMM Adreno(TM) 750",
            "QUALCOMM Adreno(TM) 810",
            "QUALCOMM Adreno(TM) 830",
            "QUALCOMM Adreno(TM) 840",
            "QUALCOMM Adreno(TM) 850"}) {
        if (!is_supported_adreno_opencl_device("QUALCOMM", name, kVer30, kFullExts, reason) || !reason.empty()) {
            fail(std::string("Expected verified Adreno GPU to pass OpenCL gate: ") + name + " (" + reason + ")");
        }
    }
    if (!is_supported_adreno_opencl_device("Qualcomm", "Adreno (TM) 830", kVer30, kQcomShuffleExts, reason)) {
        fail("Expected cl_qcom_subgroup_shuffle to satisfy subgroup shuffle requirement");
    }

    // Unverified/older/unknown Adreno generations (A6x, 710-740, unknown 860/8100, desktop X1-85) MUST be rejected.
    for (const char * name : {
            "QUALCOMM Adreno(TM) 618",
            "QUALCOMM Adreno(TM) 650",
            "QUALCOMM Adreno(TM) 730",
            "QUALCOMM Adreno(TM) 740",
            "QUALCOMM Adreno(TM) 860",
            "QUALCOMM Adreno(TM) 8100",
            "Qualcomm(R) Adreno(TM) X1-85 GPU"}) {
        if (is_supported_adreno_opencl_device("QUALCOMM", name, kVer30, kFullExts, reason) ||
            reason != "unsupported-adreno-gen") {
            fail(std::string("Expected unsupported-adreno-gen for ") + name + ", got: " + reason);
        }
    }

    // Non-Adreno GPUs (POCO X8 Pro Max Mali-G925, Samsung Xclipse, Tensor Mali-G715) MUST be rejected.
    if (is_supported_adreno_opencl_device("ARM", "Mali-G925-Immortalis MC11", kVer30, kFullExts, reason) ||
        reason != "non-adreno-gpu") {
        fail("Expected non-adreno-gpu for Arm Immortalis-G925");
    }
    if (is_supported_adreno_opencl_device("Samsung", "Xclipse 950", kVer30, kFullExts, reason) ||
        reason != "non-adreno-gpu") {
        fail("Expected non-adreno-gpu for Samsung Xclipse");
    }
    if (is_supported_adreno_opencl_device("ARM", "Mali-G715", kVer30, kFullExts, reason) ||
        reason != "non-adreno-gpu") {
        fail("Expected non-adreno-gpu for Google Tensor Mali-G715");
    }

    // OpenCL version < 3.0 MUST be rejected.
    if (is_supported_adreno_opencl_device("QUALCOMM", "QUALCOMM Adreno(TM) 830", "OpenCL 2.0 QUALCOMM", kFullExts, reason) ||
        reason != "opencl-3.0-required") {
        fail("Expected opencl-3.0-required for OpenCL 2.0 driver");
    }

    // Missing required extensions MUST be rejected with specific reasons.
    if (is_supported_adreno_opencl_device(
            "QUALCOMM", "QUALCOMM Adreno(TM) 830", kVer30,
            "cl_khr_subgroups cl_khr_subgroup_extended_types cl_khr_subgroup_shuffle", reason) ||
        reason != "missing-cl-khr-fp16") {
        fail("Expected missing-cl-khr-fp16");
    }
    if (is_supported_adreno_opencl_device(
            "QUALCOMM", "QUALCOMM Adreno(TM) 830", kVer30,
            "cl_khr_fp16 cl_khr_subgroup_extended_types cl_khr_subgroup_shuffle", reason) ||
        reason != "missing-cl-khr-subgroups") {
        fail("Expected missing-cl-khr-subgroups");
    }
    if (is_supported_adreno_opencl_device(
            "QUALCOMM", "QUALCOMM Adreno(TM) 830", kVer30,
            "cl_khr_fp16 cl_khr_subgroups cl_khr_subgroup_shuffle", reason) ||
        reason != "missing-cl-khr-subgroup-extended-types") {
        fail("Expected missing-cl-khr-subgroup-extended-types");
    }
    if (is_supported_adreno_opencl_device(
            "QUALCOMM", "QUALCOMM Adreno(TM) 830", kVer30,
            "cl_khr_fp16 cl_khr_subgroups cl_khr_subgroup_extended_types cl_khr_subgroup_shuffle_relative", reason) ||
        reason != "missing-subgroup-shuffle") {
        fail("Expected missing-subgroup-shuffle even with shuffle_relative substring trap");
    }

    // Dual-backend GPU status formatter checks.
    VulkanRuntimeInfo vk;
    OpenClRuntimeInfo ocl;
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::CPU, GpuBackendMode::CPU, false) != "gpu_offload=cpu-only") {
        fail("expected gpu_offload=cpu-only when neither Vulkan nor OpenCL is compiled in");
    }
    vk.compiled_in = true;
    ocl.compiled_in = true;
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::CPU, GpuBackendMode::CPU, false) !=
            "gpu_offload=vulkan+opencl-ready(off)") {
        fail("expected gpu_offload=vulkan+opencl-ready(off) before any GPU probe");
    }
    ocl.probed = true;
    ocl.last_error = "non-adreno-gpu";
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::OPENCL, GpuBackendMode::CPU, true) !=
            "gpu_offload=opencl-unavailable(non-adreno-gpu)") {
        fail("expected gpu_offload=opencl-unavailable(non-adreno-gpu) on non-Adreno device");
    }
    ocl.loaded = true;
    ocl.gpu_name = "QUALCOMM Adreno(TM) 830";
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::OPENCL, GpuBackendMode::OPENCL, false) !=
            "gpu_offload=opencl(QUALCOMM Adreno(TM) 830)") {
        fail("expected active OpenCL status");
    }
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::OPENCL, GpuBackendMode::CPU, true) !=
            "gpu_offload=opencl-fallback-cpu(QUALCOMM Adreno(TM) 830)") {
        fail("expected OpenCL CPU fallback status");
    }
    if (format_gpu_offload_status(vk, ocl, GpuBackendMode::CPU, GpuBackendMode::CPU, false) !=
            "gpu_offload=opencl-loaded(cpu-mode,QUALCOMM Adreno(TM) 830)") {
        fail("expected OpenCL loaded cpu-mode status when switched back to CPU");
    }
}

} // namespace

int main() {
    test_ladder_excludes_sve2_and_preserves_order();
    test_extract_library_dir();
    test_device_selection_scenarios();
    test_adreno_opencl_gate_and_status();
    std::cout << "C++ backend_loader_test: ladder, dir-extract, Vulkan/Mali guard, Adreno OpenCL gate, context fallback, KleidiAI/SME status checks PASSED\n";
    return 0;
}
