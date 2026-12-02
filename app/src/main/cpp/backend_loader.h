#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <string>
#include <vector>

#ifndef HANAMI_BACKEND_LOADER_HOST_TEST
#include "ggml-backend.h"
#include "llama.h"
#include <mutex>
#if defined(__ANDROID__)
#include <android/log.h>
#endif
#if defined(__unix__) || defined(__APPLE__)
#include <dlfcn.h>
#endif
#if defined(__linux__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1ULL << 20)
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1ULL << 13)
#endif
#ifndef HWCAP2_SME
#define HWCAP2_SME (1ULL << 23)
#endif
#ifndef HWCAP2_SME2
#define HWCAP2_SME2 (1ULL << 37)
#endif
#endif
#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
#define VK_NO_PROTOTYPES 1
#include <vulkan/vulkan.h>
#endif
#endif

namespace hanami::backend {

inline constexpr std::uint32_t kVkVendorIdArm = 0x13B5u;
inline constexpr std::uint32_t kVkMaliCoopmatShmemLimitBytes = 32768u;

struct CpuBackendCandidate {
    const char * tag;
    const char * soname;
    const char * isa_label;
};

// Curated ARM64 Android CPU backend priority ladder (ADR 0048):
// - Highest priority: ARMv8.6-A + fp16 + dotprod + i8mm (smmla / q4_K_8x8_q8_K) for
//   POCO X8 Pro Max (MT6991Z), Snapdragon 8 Gen 1-3 / 8 Elite / 8 Elite Gen 5,
//   Dimensity 8xxx/9xxx/9500, Exynos 2200-2500, Tensor G3-G5. On SME/SME2 SoCs,
//   statically linked Arm KleidiAI detects AT_HWCAP2 at runtime inside android_armv8.6_1.
// - Mid priority: ARMv8.2-A + fp16 + dotprod for RMX2170 (SD 720G) and SD 845-865.
// - Baseline fallback: ARMv8.0-A NEON for older Nokia / Cortex-A53-A73 devices.
// Deliberately excludes android_armv9.0_1 (SVE2 prefill regression, ggml-org/llama.cpp#29884)
// and android_armv9.2_1/9.2_2 (zero native ggml-cpu SME kernels outside KleidiAI; compile +sve,
// hypothesized to risk 128-bit SVE prefill overhead on mobile cores — see ADR 0048 & ADR 0050).
inline constexpr CpuBackendCandidate kArm64CpuVariantLadder[] = {
    {"android_armv8.6_1", "libggml-cpu-android_armv8.6_1.so", "armv8.6-a+fp16+dotprod+i8mm"},
    {"android_armv8.2_2", "libggml-cpu-android_armv8.2_2.so", "armv8.2-a+fp16+dotprod"},
    {"android_armv8.0_1", "libggml-cpu-android_armv8.0_1.so", "armv8.0-a"},
};

inline constexpr std::size_t kArm64CpuVariantCount =
        sizeof(kArm64CpuVariantLadder) / sizeof(kArm64CpuVariantLadder[0]);

struct LoadedCpuBackendInfo {
    std::string variant_tag;
    std::string isa_label;
    std::string device_desc;
    std::string dir_prefix;
    std::string last_error;
    bool dynamic_loaded = false;
    bool used_dir_fallback = false;
    bool vulkan_loaded = false;
    bool hwcap_probed = false;
    bool has_dotprod = false;
    bool has_i8mm = false;
    bool has_sme = false;
    bool has_sme2 = false;
    bool kleidiai_sme_disabled_by_env = false;
    bool available = false;
};

struct VulkanRuntimeInfo {
    bool compiled_in = false;
    bool probed = false;
    bool loaded = false;
    bool coopmat_disabled = false;
    bool coopmat_env_preset = false;
    std::uint32_t vendor_id = 0;
    std::uint32_t max_compute_shared_mem = 0;
    std::string gpu_name;
    std::string last_error;
};

// Extracts the directory prefix (including trailing '/') from a dladdr dli_fname path.
// Handles both filesystem paths ("/data/app/.../lib/arm64/liblfm3pocket.so") and
// Android extractNativeLibs=false zip paths ("/data/app/.../base.apk!/lib/arm64-v8a/liblfm3pocket.so").
inline std::string extract_library_dir(const std::string & path) {
    const std::size_t slash = path.find_last_of('/');
    if (slash == std::string::npos) return {};
    return path.substr(0, slash + 1);
}

// Pure host-testable selection state machine:
// 1. Probes bare sonames in strict priority order (resolved straight from the uncompressed
//    16 KB-aligned APK zip under extractNativeLibs=false on Android API 26+).
// 2. Only if EVERY bare soname fails (even baseline android_armv8.0_1), retries the exact
//    same priority order with `dir_prefix + soname` as a defensive OEM namespace fallback.
template <typename ProbeFn, typename ErrorFn>
inline LoadedCpuBackendInfo select_cpu_backend_from_ladder(
        ProbeFn && probe,
        const std::string & dir_prefix,
        ErrorFn && error_fn) {
    LoadedCpuBackendInfo info;
    info.dir_prefix = dir_prefix;
    std::string last_err;
    for (std::size_t i = 0; i < kArm64CpuVariantCount; ++i) {
        const auto & c = kArm64CpuVariantLadder[i];
        if (probe(c.soname)) {
            info.variant_tag = c.tag;
            info.isa_label = c.isa_label;
            info.dynamic_loaded = true;
            info.available = true;
            return info;
        }
        std::string err = error_fn();
        if (!err.empty()) last_err = err;
    }
    if (!dir_prefix.empty()) {
        for (std::size_t i = 0; i < kArm64CpuVariantCount; ++i) {
            const auto & c = kArm64CpuVariantLadder[i];
            const std::string full_path = dir_prefix + c.soname;
            if (probe(full_path.c_str())) {
                info.variant_tag = c.tag;
                info.isa_label = c.isa_label;
                info.dynamic_loaded = true;
                info.used_dir_fallback = true;
                info.available = true;
                return info;
            }
            std::string err = error_fn();
            if (!err.empty()) last_err = err;
        }
    }
    info.last_error = last_err.empty() ? "no variant accepted" : last_err;
    return info;
}

template <typename ProbeFn>
inline LoadedCpuBackendInfo select_cpu_backend_from_ladder(
        ProbeFn && probe,
        const std::string & dir_prefix) {
    return select_cpu_backend_from_ladder(
            std::forward<ProbeFn>(probe),
            dir_prefix,
            []() { return std::string(); });
}

// Loads an optional dynamic backend plugin (e.g. libggml-vulkan.so when HANAMI_GGML_VULKAN=ON)
// using bare soname first, then dir_prefix + soname, with silent fallback on failure.
template <typename ProbeFn>
inline bool probe_optional_backend(
        ProbeFn && probe,
        const char * soname,
        const std::string & dir_prefix) {
    if (!soname || soname[0] == '\0') return false;
    if (probe(soname)) return true;
    if (!dir_prefix.empty()) {
        const std::string full_path = dir_prefix + soname;
        if (probe(full_path.c_str())) return true;
    }
    return false;
}

// ggml-org/llama.cpp#30006: on Arm Mali / Immortalis GPUs with 32 KB compute shared memory
// (e.g. POCO X8 Pro Max Immortalis-G925 MC11, Pixel 9 Mali-G715), KHR cooperative matrix
// regresses Vulkan prefill by 2.4x-8x. Disable coopmat automatically via GGML_VK_DISABLE_COOPMAT=1
// before loading libggml-vulkan.so, while leaving Qualcomm Adreno (0x5143) and Samsung Xclipse untouched.
inline bool should_disable_vk_coopmat(std::uint32_t vendor_id, std::uint32_t max_compute_shared_mem_bytes) {
    return vendor_id == kVkVendorIdArm
            && max_compute_shared_mem_bytes > 0
            && max_compute_shared_mem_bytes <= kVkMaliCoopmatShmemLimitBytes;
}

// Formats unambiguous GPU offload status for nativeBuildInfo() / Diagnostics.
inline std::string format_gpu_offload_status(
        const VulkanRuntimeInfo & vk,
        bool last_model_used_gpu,
        bool last_model_gpu_fallback) {
    if (!vk.compiled_in) return "gpu_offload=cpu-only";
    if (!vk.probed) return "gpu_offload=vulkan-ready(off)";
    if (!vk.loaded) {
        return "gpu_offload=vulkan-unavailable(" +
                (vk.last_error.empty() ? std::string("load-failed") : vk.last_error) + ")";
    }
    const std::string label = vk.gpu_name.empty() ? std::string("unknown") : vk.gpu_name;
    const std::string coop = vk.coopmat_disabled ? ",coopmat=off" : "";
    if (last_model_gpu_fallback) {
        return "gpu_offload=vulkan-fallback-cpu(" + label + coop + ")";
    }
    if (last_model_used_gpu) {
        return "gpu_offload=vulkan(" + label + coop + ")";
    }
    return "gpu_offload=vulkan-loaded(cpu-mode," + label + coop + ")";
}

// Pure state-machine helper for context creation with GPU->CPU reload fallback.
// Attempts create_ctx(/*use_gpu=*/gpu_offload_active). If GPU offload is active and context
// creation returns nullptr (e.g. Vulkan KV/compute OOM or driver error), marks gpu_offload_active
// false + gpu_fallback true, calls reload_cpu_model() (which must free the GPU model first and
// reload strictly on CPU), and retries create_ctx(/*use_gpu=*/false).
template <typename CtxPtr, typename CreateCtxFn, typename ReloadCpuFn>
inline CtxPtr try_context_with_cpu_fallback(
        bool & gpu_offload_active,
        bool & gpu_fallback,
        CreateCtxFn && create_ctx,
        ReloadCpuFn && reload_cpu_model) {
    CtxPtr ctx = create_ctx(gpu_offload_active);
    if (ctx != nullptr || !gpu_offload_active) {
        return ctx;
    }
    gpu_offload_active = false;
    gpu_fallback = true;
    if (!reload_cpu_model()) {
        return nullptr;
    }
    return create_ctx(false);
}

// Mirrors kleidiai.cpp's GGML_KLEIDIAI_SME=0 kill-switch parsing (non-negative decimal integer == 0).
inline bool is_kleidiai_sme_env_disabled(const char * env_val) {
    if (!env_val || env_val[0] == '\0') return false;
    char * end = nullptr;
    const long v = std::strtol(env_val, &end, 10);
    return end != env_val && *end == '\0' && v == 0;
}

// Formats unambiguous runtime KleidiAI NEON/DOTPROD/I8MM status for nativeBuildInfo() / Diagnostics.
// KleidiAI in llama.cpp b12927 dispatches via runtime AT_HWCAP/AT_HWCAP2 (independent of variant
// compile flags), so when hwcap_probed is true we reflect live DOTPROD/I8MM capabilities directly
// (e.g. an asimddp-without-asimdhp CPU on android_armv8.0_1 still activates DOTPROD kernels).
// Hardware SME/SME2 capability is reported separately by format_hw_sme_status() so base-SME SoCs
// (where KleidiAI accelerates only Q8_0/F32, not Q4_K/Q4_0) are never mislabeled as running Q4_K SME.
inline std::string format_kleidiai_status(const LoadedCpuBackendInfo & info, bool compiled_in) {
    if (!compiled_in) return "kleidiai=off";
    if (!info.available) return "kleidiai=compiled(unavailable)";
    if (info.hwcap_probed) {
        if (info.has_i8mm) return "kleidiai=active(i8mm)";
        if (info.has_dotprod) return "kleidiai=active(dotprod)";
        if (info.variant_tag == "android_armv8.0_1") return "kleidiai=compiled(inactive:armv8.0)";
        return "kleidiai=compiled(inactive)";
    }
    if (info.variant_tag == "android_armv8.6_1") return "kleidiai=active(i8mm)";
    if (info.variant_tag == "android_armv8.2_2") return "kleidiai=active(dotprod)";
    if (info.variant_tag == "android_armv8.0_1") return "kleidiai=compiled(inactive:armv8.0)";
    return "kleidiai=compiled";
}

// Separately reports hardware SME/SME2 capability and GGML_KLEIDIAI_SME=0 override state.
// Base SME without SME2 only covers Q8_0/F32 in KleidiAI (Q4_K/Q4_0 require SME2), so it is
// tagged explicitly as sme(q8+f32-only).
inline std::string format_hw_sme_status(const LoadedCpuBackendInfo & info) {
    if (!info.has_sme) return "hw_sme=none";
    if (info.kleidiai_sme_disabled_by_env) {
        return info.has_sme2 ? "hw_sme=sme2(disabled-by-env)" : "hw_sme=sme(disabled-by-env)";
    }
    return info.has_sme2 ? "hw_sme=sme2" : "hw_sme=sme(q8+f32-only)";
}

#ifndef HANAMI_BACKEND_LOADER_HOST_TEST

inline LoadedCpuBackendInfo & mutable_backend_info() {
    static LoadedCpuBackendInfo info;
    return info;
}

inline std::mutex & vulkan_info_mutex() {
    static std::mutex mu;
    return mu;
}

inline VulkanRuntimeInfo & mutable_vulkan_info_locked() {
    static VulkanRuntimeInfo info = [] {
        VulkanRuntimeInfo init;
#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
        init.compiled_in = true;
#endif
        return init;
    }();
    return info;
}

inline void ensure_backend_initialized() {
    static std::once_flag init_once;
    std::call_once(init_once, [] {
        LoadedCpuBackendInfo info;
#if defined(HANAMI_GGML_BACKEND_DL) && defined(__aarch64__)
        std::string dir_prefix;
#if defined(__unix__) || defined(__APPLE__)
        Dl_info dl_info{};
        if (dladdr(reinterpret_cast<const void *>(&ensure_backend_initialized), &dl_info) != 0
                && dl_info.dli_fname != nullptr) {
            dir_prefix = extract_library_dir(dl_info.dli_fname);
        }
#endif
        info = select_cpu_backend_from_ladder(
                [](const char * path) -> bool {
                    return ggml_backend_load(path) != nullptr;
                },
                dir_prefix,
                []() -> std::string {
#if defined(__unix__) || defined(__APPLE__)
                    const char * err = dlerror();
                    return err ? std::string(err) : std::string();
#else
                    return {};
#endif
                });
#if defined(__linux__) && defined(__aarch64__)
        const unsigned long hwcap = getauxval(AT_HWCAP);
        const unsigned long hwcap2 = getauxval(AT_HWCAP2);
        info.hwcap_probed = true;
        info.has_dotprod = (hwcap & HWCAP_ASIMDDP) != 0;
        info.has_i8mm = (hwcap2 & HWCAP2_I8MM) != 0;
        info.has_sme = (hwcap2 & HWCAP2_SME) != 0;
        info.has_sme2 = (hwcap2 & HWCAP2_SME2) != 0;
        info.kleidiai_sme_disabled_by_env =
                is_kleidiai_sme_env_disabled(std::getenv("GGML_KLEIDIAI_SME"));
#endif
#if defined(__ANDROID__)
        if (info.dynamic_loaded) {
            __android_log_print(
                    ANDROID_LOG_INFO, "HanamiNative",
                    "Loaded ggml CPU backend variant: %s (%s)%s",
                    info.variant_tag.c_str(),
                    info.isa_label.c_str(),
                    info.used_dir_fallback ? " [dir-fallback]" : "");
        } else {
            __android_log_print(
                    ANDROID_LOG_ERROR, "HanamiNative",
                    "Failed to load any ggml CPU backend variant (dir_prefix=%s, err=%s)",
                    info.dir_prefix.c_str(),
                    info.last_error.c_str());
        }
#endif
#else
        info.variant_tag = "static";
#if defined(__x86_64__)
        info.isa_label = "x86_64";
#elif defined(__aarch64__)
        info.isa_label = "arm64-v8a";
#else
        info.isa_label = "native";
#endif
#endif
        llama_backend_init();

        ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (cpu_dev != nullptr) {
            info.available = true;
            const char * desc = ggml_backend_dev_description(cpu_dev);
            if (desc != nullptr) {
                info.device_desc = desc;
            }
        } else {
            info.available = false;
            if (info.last_error.empty()) {
                info.last_error = "no CPU device registered";
            }
        }
        mutable_backend_info() = std::move(info);
    });
}

inline const LoadedCpuBackendInfo & loaded_cpu_backend_info() {
    ensure_backend_initialized();
    return mutable_backend_info();
}

#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
inline bool probe_vulkan_device_for_mali_guard(VulkanRuntimeInfo & vk) {
    if (std::getenv("GGML_VK_DISABLE_COOPMAT") != nullptr) {
        vk.coopmat_env_preset = true;
        vk.coopmat_disabled = true;
    }
#if defined(__unix__) || defined(__APPLE__)
    void * handle = dlopen("libvulkan.so", RTLD_LAZY | RTLD_LOCAL);
    if (!handle) {
        vk.last_error = "libvulkan-missing";
        return false;
    }
    // ggml-vulkan links against Android API 29+ Vulkan 1.1 core symbols (vkGetPhysicalDeviceFeatures2).
    // Check both the loader export and the selected physical device's apiVersion below so Android 8-9
    // or Vulkan 1.0-only GPUs fail fast cleanly before attempting dlopen.
    if (dlsym(handle, "vkGetPhysicalDeviceFeatures2") == nullptr) {
        dlclose(handle);
        vk.last_error = "vulkan-1.1-required";
        return false;
    }
    auto p_get_inst_proc = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
            dlsym(handle, "vkGetInstanceProcAddr"));
    auto p_create_inst = p_get_inst_proc
            ? reinterpret_cast<PFN_vkCreateInstance>(p_get_inst_proc(VK_NULL_HANDLE, "vkCreateInstance"))
            : reinterpret_cast<PFN_vkCreateInstance>(dlsym(handle, "vkCreateInstance"));
    if (!p_create_inst) {
        dlclose(handle);
        vk.last_error = "vkCreateInstance-missing";
        return false;
    }

    VkApplicationInfo app_info{};
    app_info.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app_info.pApplicationName = "Hanami";
    app_info.apiVersion = VK_API_VERSION_1_0;

    VkInstanceCreateInfo create_info{};
    create_info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    create_info.pApplicationInfo = &app_info;

    VkInstance instance = VK_NULL_HANDLE;
    if (p_create_inst(&create_info, nullptr, &instance) != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        dlclose(handle);
        vk.last_error = "vkCreateInstance-failed";
        return false;
    }

    auto p_enum_devs = p_get_inst_proc
            ? reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(p_get_inst_proc(instance, "vkEnumeratePhysicalDevices"))
            : reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(dlsym(handle, "vkEnumeratePhysicalDevices"));
    auto p_get_props = p_get_inst_proc
            ? reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(p_get_inst_proc(instance, "vkGetPhysicalDeviceProperties"))
            : reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(dlsym(handle, "vkGetPhysicalDeviceProperties"));
    auto p_destroy_inst = p_get_inst_proc
            ? reinterpret_cast<PFN_vkDestroyInstance>(p_get_inst_proc(instance, "vkDestroyInstance"))
            : reinterpret_cast<PFN_vkDestroyInstance>(dlsym(handle, "vkDestroyInstance"));

    uint32_t count = 0;
    uint32_t device_api_version = 0;
    if (p_enum_devs && p_get_props && p_enum_devs(instance, &count, nullptr) == VK_SUCCESS && count > 0) {
        std::vector<VkPhysicalDevice> devs(count);
        if (p_enum_devs(instance, &count, devs.data()) == VK_SUCCESS) {
            for (uint32_t i = 0; i < count; ++i) {
                VkPhysicalDeviceProperties props{};
                p_get_props(devs[i], &props);
                if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU) continue;
                vk.vendor_id = props.vendorID;
                vk.max_compute_shared_mem = props.limits.maxComputeSharedMemorySize;
                vk.gpu_name = props.deviceName;
                device_api_version = props.apiVersion;
                break;
            }
        }
    }

    if (p_destroy_inst) {
        p_destroy_inst(instance, nullptr);
    }
    dlclose(handle);

    if (device_api_version != 0 && device_api_version < VK_API_VERSION_1_1) {
        vk.last_error = "vulkan-1.1-required";
        return false;
    }

    // ggml-vulkan only exposes the Arm Mali 32 KB shmem coopmat toggle via GGML_VK_DISABLE_COOPMAT.
    // Mutating process env in a multithreaded app carries a low bionic getenv() race risk, so this
    // runs at most once inside std::call_once immediately before dlopen("libggml-vulkan.so") on the
    // dedicated inference worker, and uses overwrite=0 so explicit env overrides stay intact.
    if (!vk.coopmat_env_preset && should_disable_vk_coopmat(vk.vendor_id, vk.max_compute_shared_mem)) {
        setenv("GGML_VK_DISABLE_COOPMAT", "1", 0);
        vk.coopmat_disabled = true;
    }
    return true;
#else
    (void) vk;
    return true;
#endif
}
#endif

// Lazily loads libggml-vulkan.so on first opt-in GPU model load (ADR 0051).
// When GPU offload stays OFF (default), libggml-vulkan.so is never dlopen'd.
inline VulkanRuntimeInfo ensure_vulkan_backend_loaded() {
    ensure_backend_initialized();
    static std::once_flag vk_once;
    std::call_once(vk_once, [] {
        VulkanRuntimeInfo vk;
#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
        vk.compiled_in = true;
        vk.probed = true;
        const bool vk_loader_ok = probe_vulkan_device_for_mali_guard(vk);
#if defined(HANAMI_GGML_BACKEND_DL) && defined(__aarch64__)
        if (vk_loader_ok) {
            const std::string & dir_prefix = loaded_cpu_backend_info().dir_prefix;
            const bool dl_ok = probe_optional_backend(
                    [](const char * path) -> bool {
                        return ggml_backend_load(path) != nullptr;
                    },
                    "libggml-vulkan.so",
                    dir_prefix);
            if (dl_ok && llama_supports_gpu_offload()) {
                vk.loaded = true;
                if (vk.gpu_name.empty()) {
                    ggml_backend_dev_t gpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_GPU);
                    if (!gpu_dev) gpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_IGPU);
                    if (gpu_dev) {
                        const char * desc = ggml_backend_dev_description(gpu_dev);
                        if (desc) vk.gpu_name = desc;
                    }
                }
            } else if (vk.last_error.empty()) {
                vk.last_error = dl_ok ? "no-gpu-device" : "dlopen-failed";
            }
        }
#else
        if (vk_loader_ok && llama_supports_gpu_offload()) {
            vk.loaded = true;
        } else if (vk.last_error.empty()) {
            vk.last_error = "no-gpu-device";
        }
#endif
#if defined(__ANDROID__)
        __android_log_print(
                vk.loaded ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, "HanamiNative",
                "Vulkan opt-in backend: loaded=%d gpu=%s vendor=0x%x shmem=%u coopmat_disabled=%d err=%s",
                vk.loaded ? 1 : 0,
                vk.gpu_name.c_str(),
                vk.vendor_id,
                vk.max_compute_shared_mem,
                vk.coopmat_disabled ? 1 : 0,
                vk.last_error.c_str());
#endif
#endif
        std::lock_guard<std::mutex> lock(vulkan_info_mutex());
        mutable_vulkan_info_locked() = std::move(vk);
    });
    std::lock_guard<std::mutex> lock(vulkan_info_mutex());
    return mutable_vulkan_info_locked();
}

inline VulkanRuntimeInfo current_vulkan_info() {
    std::lock_guard<std::mutex> lock(vulkan_info_mutex());
    return mutable_vulkan_info_locked();
}

#endif // HANAMI_BACKEND_LOADER_HOST_TEST

} // namespace hanami::backend
