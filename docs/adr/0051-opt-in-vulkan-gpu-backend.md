# ADR 0051 — Opt-in Vulkan GPU backend plugin with lazy loading and Arm Mali cooperative-matrix guard

- Status: Accepted
- Date: 2026-12-02
- Related: [#379](https://github.com/NotCherry/LFM3Pocket/pull/379), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md), [`VOICE_GPU_NPU_SPIKE_164.md`](../VOICE_GPU_NPU_SPIKE_164.md), [`PERF_ARM64.md`](../PERF_ARM64.md)
- Amended: 2026-12-07 ([#396](https://github.com/NotCherry/LFM3Pocket/pull/396), [ADR 0054](0054-stacked-lossless-speculative-decoding.md): CPU-only loads use an empty accelerator list so the context keeps its own threadpool. Listing a CPU device is not that path.)

## Context

Hanami's phone `arm64-v8a` builds load dynamic CPU backend variants (`GGML_BACKEND_DL`) with offline-vendored Arm KleidiAI micro-kernels ([ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md)). CPU inference remains the universal default on Android, while modern flagship mobile GPUs — Arm Immortalis-G925, Arm Mali-G715, Qualcomm Adreno 7xx/8xx, and Samsung Xclipse — can offload transformer layers via `ggml-vulkan` when the user opts in.

Shipping Vulkan safely on Android requires addressing four failure modes:

1. **Zero cost or crash risk for CPU-only users:** Linking the main JNI library against Vulkan or loading the Vulkan plugin eagerly at startup risks driver crashes, extra RSS, and startup latency even when GPU offload is disabled.
2. **Arm Mali / Immortalis 32 KB shared-memory cooperative-matrix regression (`llama.cpp#30006`):** Upstream `ggml-vulkan` enables `VK_KHR_cooperative_matrix` by default on Arm GPUs (`vendorID == 0x13B5`), causing severe prefill regressions (reported 2.4–8× slower) and shader/pipeline instability on Mali/Immortalis GPUs with ≤32 KB compute shared memory unless cooperative matrix is disabled before Vulkan backend initialization.
3. **True CPU-only isolation and recovery across both model load and context creation:** Once a dynamic Vulkan backend is registered in a process, leaving `llama.cpp`'s device list or compute-op/KV offload defaults unrestricted can still touch the Vulkan driver during subsequent CPU loads or fallbacks. In addition, GPU memory exhaustion often happens at context/KV allocation rather than weight loading.
4. **Reproducible Android cross-builds and Android 8–9 compatibility:** Compiling `ggml-vulkan` requires C++ Vulkan and SPIR-V headers that must be version-pinned (matching [ADR 0049](0049-offline-arm-kleidiai.md)'s checksum-verified vendoring discipline) rather than drifting with host OS packages. Because `ggml-vulkan` requires Vulkan 1.1 core symbols (Android 10 / API 29+), the plugin must stay isolated from the API 26 main JNI library so Android 8–9 devices keep working seamlessly.

## Decision

1. **Opt-in dynamic Vulkan plugin on `arm64-v8a` phone builds:**
   - GitHub phone `arm64-v8a` builds package `libggml-vulkan.so` as a `GGML_BACKEND_DL` plugin built against SHA-256-pinned Khronos Vulkan-Headers, Vulkan-Hpp, and SPIRV-Headers.
   - The main JNI library has zero eager dependency on `libvulkan.so` or `libggml-vulkan.so` (verified by CI).
   - Emulator `x86_64` builds and default F-Droid builds remain CPU-only; the GPU offload control is hidden in builds compiled without Vulkan.
2. **Default OFF with strict lazy loading and Android 10+ / Vulkan 1.1 gating:**
   - GPU offload is disabled by default and exposed under Advanced Settings, taking effect on the next model load.
   - When disabled, neither `libvulkan.so` nor `libggml-vulkan.so` is ever opened.
   - On first opt-in GPU load, Hanami probes `libvulkan.so` dynamically without static linkage, verifies Vulkan 1.1 support on both the loader and physical device, and only then loads `libggml-vulkan.so`.
3. **Automatic Arm Mali / Immortalis cooperative-matrix guard:**
   - Before initializing the Vulkan backend, if the probed GPU is Arm (`0x13B5`) with `0 < maxComputeSharedMemorySize <= 32768`, Hanami disables Vulkan cooperative matrix automatically via `GGML_VK_DISABLE_COOPMAT=1` (preserving any explicit environment override). Non-Arm GPUs (Adreno, Xclipse) keep cooperative matrix enabled.
4. **True CPU-only fallback for both model loading and context allocation:**
   - CPU-only loads (when GPU offload is Off, or after fallback) pass an empty accelerator list and disable KV and compute-op GPU offload, so turning GPU offload off takes effect on the next model reload without restarting the process ([ADR 0054](0054-stacked-lossless-speculative-decoding.md)). ~~They explicitly restrict the model device list to the CPU backend.~~ Listing a CPU device bypasses the persistent threadpool.
   - If Vulkan model loading fails, Hanami retries strictly on CPU.
   - If Vulkan context allocation fails (KV/compute OOM or driver error) during chat, media, benchmark, or speech sessions, Hanami releases the GPU-resident model to reclaim unified mobile RAM, reloads strictly on CPU (re-attaching any multimodal projector), and retries context creation.
   - Multimodal projectors remain CPU-only until on-device GPU stability is validated.

## Consequences

- **Zero overhead when off:** CPU-only users pay zero Vulkan startup time, zero driver probing, and zero extra runtime memory; `x86_64` emulator E2E and F-Droid builds remain unchanged.
- **APK footprint:** In Stage 1 CI (`arm64-v8a` phone debug APK), uncompressed 16 KB-aligned `libggml-vulkan.so` (with compiled SPIR-V shaders) adds **25.08 MB** (`APK` grows from `48.82 MB` to `73.93 MB`; `lib/arm64-v8a` total grows from `34.37 MB` to `59.46 MB`).
- **Process-lifetime probe caching:** A failed Vulkan loader/device initialization is cached for the process lifetime and stays on CPU until the app is restarted (noted in the Settings hint).
- **No unmeasured performance claims:** Physical on-device Vulkan vs CPU+KleidiAI throughput, TTFT, RSS, and thermal measurements on Adreno, Mali/Immortalis, and Xclipse devices remain to be collected (tracked in [`PERF_ARM64.md`](../PERF_ARM64.md) and [`VOICE_GPU_NPU_SPIKE_164.md`](../VOICE_GPU_NPU_SPIKE_164.md)).

## Alternatives considered

- **Make Vulkan the default backend on `arm64-v8a`:** Rejected until multi-SoC physical hardware benchmarks prove consistent latency and stability wins across Adreno, Mali/Immortalis, and Xclipse under Android LMK pressure.
- **Link `libvulkan.so` directly or load `libggml-vulkan.so` eagerly at startup:** Rejected; breaks Android 8–9 API 26 parity and exposes CPU-only users to OEM Vulkan driver crashes.
- **Rely on unpinned CI runner apt packages (`libvulkan-dev`, `spirv-headers`):** Rejected; runner image upgrades silently change header versions relative to pinned `llama.cpp`. Pinning Khronos source tarballs by tag + SHA-256 keeps header inputs deterministic while still allowing local developer fallback.
- **Expose a manual cooperative-matrix toggle in Settings:** Rejected; auto-detecting Arm ≤32 KB shared-memory GPUs handles `llama.cpp#30006` transparently while respecting environment overrides for diagnostics.
