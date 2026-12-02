# ADR 0051 — Opt-in Vulkan GPU backend (`libggml-vulkan.so`) with lazy `dlopen` and Arm Mali cooperative-matrix guard

- Status: Accepted
- Date: 2026-12-02
- Related: [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md), [`VOICE_GPU_NPU_SPIKE_164.md`](../VOICE_GPU_NPU_SPIKE_164.md), [`PERF_ARM64.md`](../PERF_ARM64.md)

## Context

Hanami's phone ARM64 runtime uses `GGML_BACKEND_DL=ON` with three curated dynamic CPU variants (`android_armv8.6_1`, `8.2_2`, `8.0_1`) and offline-vendored Arm KleidiAI micro-kernels ([ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md)). While CPU inference is the universal, predictable default on Android, flagship mobile GPUs — notably Arm Immortalis-G925 (MediaTek Dimensity 9500s / POCO X8 Pro Max), Arm Mali-G715 (Google Tensor G4), Qualcomm Adreno 7xx/8xx, and Samsung Xclipse — can offload long-prompt prefill and larger models via `ggml-vulkan` when the user opts in.

Shipping Vulkan safely on Android requires solving four real failure modes:

1. **Zero regression for CPU-only users and devices without working Vulkan drivers:** Eagerly linking `libvulkan.so` or eagerly calling `dlopen("libggml-vulkan.so")` at process startup risks driver crashes, extra RSS, and startup latency even when the user never enables GPU offload.
2. **Arm Mali / Immortalis 32 KB shared-memory cooperative-matrix bug (`llama.cpp#30006`):** Upstream `ggml-vulkan` enables `VK_KHR_cooperative_matrix` by default on Arm GPUs (`vendorID == 0x13B5`), which can exceed 32 KB compute shared memory (`maxComputeSharedMemorySize <= 32768`) and cause shader/pipeline failures or hangs on Mali/Immortalis GPUs unless `GGML_VK_DISABLE_COOPMAT=1` is set before Vulkan backend initialization.
3. **Hermetic Android cross-compilation of `ggml-vulkan`:** `ggml-vulkan` requires C++ Vulkan headers (`<vulkan/vulkan.hpp>`), `SPIRV-Headers`, and host-built `vulkan-shaders-gen` + `glslc`. Adding raw host `/usr/include` to Android NDK include paths pollutes bionic headers and breaks cross-compilation.
4. **Driver instability / VRAM OOM on mobile:** Mobile Vulkan drivers vary widely across OEMs and Android versions; a failed GPU model load must never brick inference.

## Decision

1. **Package `libggml-vulkan.so` as a dynamic `GGML_BACKEND_DL` plugin on `arm64-v8a` phone builds (`HANAMI_GGML_VULKAN=ON`):**
   - Enabled in phone ARM64 CI (`.github/workflows/build-apk.yml`) and release builds (`.github/workflows/release.yml`), verified via `.github/scripts/assert-cpu-variants-in-apk.py --require-vulkan`.
   - `x86_64` emulator `smoke` builds and F-Droid default builds remain `HANAMI_GGML_VULKAN=OFF` (no extra host shader-toolchain requirement for F-Droid or emulator tests).
   - CMake isolates Khronos `vulkan/` (+ `vk_video/`) and `spirv/` headers into dedicated build subdirectories (`vulkan-headers-isolated`, `spirv-headers-isolated`, `spirv-headers-cmake`) so host `/usr/include` is never exposed to Android bionic compilation, generates a minimal host toolchain file (`hanami-vk-host-toolchain.cmake`) for `ExternalProject_Add(vulkan-shaders-gen)`, links `libggml-vulkan.so` against NDK bionic `libvulkan.so`, and keeps `liblfm3pocket.so` completely free of `DT_NEEDED` entries on `libvulkan.so` or `libggml-vulkan.so` (enforced by `assert-cpu-variants-in-apk.py`).
2. **Default OFF, opt-in Advanced Settings toggle (`settings_gpu_offload`):**
   - `InferenceSettings.gpuOffload` defaults to `false` and persists in DataStore (`gpu_offload`).
   - Exposed in Advanced Settings (`InferenceSettingsSection`) with serialized async persistence (never committing unconfirmed text fields) and localized EN/PL labels and hints.
   - Takes effect on the next model load / reload.
3. **Strict lazy `dlopen` + pre-init Arm Mali/Immortalis cooperative-matrix guard (`backend_loader.h`):**
   - `ensure_backend_initialized()` loads ONLY the curated CPU variant; when `gpuOffload == false`, neither `libvulkan.so` nor `libggml-vulkan.so` is ever opened.
   - Only when `loadModelWithOptions(..., gpuOffload = true)` is invoked does `ensure_vulkan_backend_loaded()` run (guarded by `std::call_once`):
     - Probes `libvulkan.so` via `dlopen` + `VK_NO_PROTOTYPES` and creates a minimal temporary `VkInstance` to read physical device `vendorID`, `deviceName`, and `limits.maxComputeSharedMemorySize`.
     - If `vendorID == 0x13B5` (Arm) and `0 < maxComputeSharedMemorySize <= 32768`, calls `setenv("GGML_VK_DISABLE_COOPMAT", "1", 0)` before loading `libggml-vulkan.so` (using `overwrite = 0` so an explicit environment override is still respected).
     - Loads `libggml-vulkan.so` via `ggml_backend_load` (bare soname first for `extractNativeLibs="false"`, then explicit directory fallback).
4. **Automatic CPU fallback and conservative multimodal projector:**
   - When `gpuOffload == true` and Vulkan initializes with a usable GPU device (`llama_supports_gpu_offload()`), `load_model_impl` sets `params.n_gpu_layers = -1`. If GPU model load fails, it retries cleanly with `n_gpu_layers = 0` (CPU-only) and records `fallback-to-cpu` in `nativeBuildInfo()`.
   - Multimodal projector (`mtmd_context_params.use_gpu`) stays `false` until on-device Omni/VL projector stability is validated.
   - Diagnostics (`nativeBuildInfo()` and `CrashLogSettingsSection.formatInferenceLimits`) report both user intent (`gpuOffload=true|false`) and live Vulkan backend state (`gpu=off`, `gpu=vulkan(active,device=...,mali-coopmat=disabled)`, `gpu=vulkan(fallback-to-cpu,...)`, or `gpu=vulkan(unavailable)`).

## Consequences

- **Zero overhead when off:** Users who leave GPU offload disabled pay zero startup latency, zero Vulkan driver initialization, and zero runtime memory overhead; CPU-only `x86_64` emulator E2E and F-Droid builds stay unchanged.
- **APK size:** Phone ARM64 APKs grow by the uncompressed 16 KB-aligned `libggml-vulkan.so` plugin (containing compiled SPIR-V shaders). Exact CI-measured size is logged in `Native size summary` by `assert-cpu-variants-in-apk.py`.
- **Safe Mali/Immortalis bring-up:** Arm Mali/Immortalis 32 KB shared-memory GPUs avoid the known `coopmat` failure mode automatically without user-facing env vars.
- **No unmeasured performance claims:** Actual pp/tg tok/s, TTFT, RSS, and thermal deltas for Vulkan vs CPU+KleidiAI on Adreno, Mali/Immortalis, and Xclipse devices remain to be measured on physical hardware (tracked in [`PERF_ARM64.md`](../PERF_ARM64.md) and [`VOICE_GPU_NPU_SPIKE_164.md`](../VOICE_GPU_NPU_SPIKE_164.md)).

## Alternatives considered

- **Make Vulkan the default backend on ARM64:** Rejected. Mobile Vulkan driver bugs, first-load pipeline compilation jitter, and shared-RAM pressure under Android LMK make opt-in safer until multi-SoC physical benchmarks prove consistent wins.
- **Static-link Vulkan or eagerly load `libggml-vulkan.so` at startup:** Rejected. Forces `libvulkan.so` resolution and driver probing even for CPU-only users and devices with broken Vulkan loaders.
- **Expose a raw user toggle for `GGML_VK_DISABLE_COOPMAT`:** Rejected. Users should not need to know GPU shared-memory sizes; auto-detecting `vendorID == 0x13B5 && maxComputeSharedMemorySize <= 32768` solves the known Mali/Immortalis bug transparently while still allowing an environment override for debugging.
