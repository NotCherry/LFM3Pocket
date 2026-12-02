# ADR 0052 — Opt-in Qualcomm Adreno OpenCL backend plugin with strict device capability gating

- Status: Accepted
- Date: 2026-12-02
- Related: [#384](https://github.com/NotCherry/LFM3Pocket/pull/384), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md)

## Context

Hanami's phone `arm64-v8a` builds ship dynamic CPU backend variants with Arm KleidiAI ([ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md)) and an opt-in Vulkan GPU plugin ([ADR 0051](0051-opt-in-vulkan-gpu-backend.md)). On recent Qualcomm Snapdragon flagships (Adreno 750, 810, 830, 840, 850), upstream `llama.cpp` maintains dedicated open-source OpenCL C Adreno kernels (`ggml-opencl` with `GGML_OPENCL_USE_ADRENO_KERNELS=ON`) that can complement Vulkan for quantized LLM offload.

Shipping an OpenCL backend safely on Android requires addressing five constraints:

1. **Zero impact on non-Adreno and CPU-only devices:** MediaTek (Arm Mali / Immortalis), Samsung Exynos (Xclipse), Google Tensor, and older Adreno A6x/710–740 GPUs either lack Android vendor `libOpenCL.so` or lack the OpenCL 3.0 subgroup extensions required by `ggml-opencl`. The backend must never be opened on unsupported GPUs or when GPU offload is off.
2. **Android 12+ linker namespace and unversioned vendor library resolution:** Android restricts access to `/vendor/lib64/libOpenCL.so` unless `<uses-native-library android:name="libOpenCL.so" android:required="false" />` is declared in the manifest. In addition, the APK must never package a build-time OpenCL ICD loader (which would shadow the vendor driver), and the compiled plugin must link against unversioned `libOpenCL.so` with unversioned ELF symbols matching Qualcomm's vendor library.
3. **FOSS / F-Droid supply-chain parity:** Upstream `ggml-opencl` includes an optional proprietary Qualcomm binary kernel library (`GGML_OPENCL_USE_ADRENO_BIN_KERNELS`, Windows-on-ARM64 only). Hanami must keep proprietary binary kernels strictly disabled and pin its OpenCL headers and build-time ICD link stub by release tag and SHA-256 checksum.
4. **Strict per-backend device isolation:** Because a user may switch between Off (CPU), Vulkan, and Adreno OpenCL within the same app process, each model load must explicitly bind only the selected backend device so a previously loaded plugin never intercepts subsequent CPU or alternate-GPU loads.
5. **On-disk kernel cache and graceful fallback:** OpenCL C kernels are compiled on-device by Qualcomm's driver on first run; caching compiled binaries in an app-private cache directory avoids repeated cold-start JIT stalls. Any unsupported device, load failure, or context/KV allocation failure must fall back cleanly to CPU-only execution.

## Decision

1. **Opt-in dynamic Adreno OpenCL plugin on `arm64-v8a` phone builds:**
   - GitHub phone `arm64-v8a` builds package `libggml-opencl.so` as a `GGML_BACKEND_DL` plugin with embedded open-source OpenCL C kernels (`GGML_OPENCL_EMBED_KERNELS=ON`, `GGML_OPENCL_USE_ADRENO_KERNELS=ON`) and proprietary binary kernels strictly disabled (`GGML_OPENCL_USE_ADRENO_BIN_KERNELS=OFF`).
   - Build inputs are SHA-256-pinned Khronos OpenCL headers and a build-time-only OpenCL ICD loader stub excluded from APK packaging whose Linux SONAME and symbol-version script are stripped so `libggml-opencl.so` records unversioned `libOpenCL.so` with zero versioned ELF symbol requirements.
   - The main JNI library has zero eager dependency on `libOpenCL.so` or `libggml-opencl.so`, and CI verifies that `libOpenCL.so` is never packaged into the APK and `libggml-opencl.so` has neither versioned `DT_NEEDED` entries nor versioned `.gnu.version_r` requirements against `libOpenCL.so`.
   - `AndroidManifest.xml` declares `<uses-native-library android:name="libOpenCL.so" android:required="false" />` so Android 12+ exposes Qualcomm's vendor OpenCL library when present without restricting installation on any device.
   - Emulator `x86_64` builds and default F-Droid builds remain CPU-only; Settings hides unavailable GPU backend options automatically.
2. **Default OFF with strict pre-flight Adreno capability gate:**
   - Settings exposes GPU offload as a segmented selector (`Off` | `Vulkan` | `Adreno OpenCL`) defaulting to `Off` (CPU-only), migrating existing legacy Vulkan toggle preferences cleanly.
   - Neither `libOpenCL.so` nor `libggml-opencl.so` is opened unless the user explicitly selects `Adreno OpenCL` and loads a model.
   - Before loading `libggml-opencl.so`, Hanami probes `libOpenCL.so` dynamically and requires ALL of the following: Qualcomm vendor, an explicit verified mobile Adreno model allowlist (`750`, `810`, `830`, `840`, `850`) aligned with upstream Adreno kernel selection, OpenCL `3.0+`, and exact whitespace-delimited extension tokens `cl_khr_fp16`, `cl_khr_subgroups`, `cl_khr_subgroup_extended_types`, and (`cl_khr_subgroup_shuffle` or `cl_qcom_subgroup_shuffle`). Any mismatch short-circuits to CPU without ever loading `libggml-opencl.so`. When the gate passes, the vendor `libOpenCL.so` handle is kept open for the process lifetime to avoid Qualcomm driver teardown crashes immediately prior to plugin load.
3. **App-private kernel cache and strict device isolation:**
   - Before initializing `libggml-opencl.so` on a verified Adreno GPU, Hanami points `GGML_OPENCL_KERNEL_CACHE_DIR` to an app-private cache subdirectory (preserving any explicit environment override).
   - Model loads explicitly bind only the requested backend device (`Vulkan`, `OpenCL`, or `CPU`), and both model-load failures and context/KV allocation failures recover automatically to strict CPU-only execution.

## Consequences

- **Zero overhead or crash risk for CPU and non-Adreno users:** CPU-only users and MediaTek/Mali, Exynos, Tensor, and older or unverified Adreno devices never load `libggml-opencl.so`; `x86_64` emulator E2E and F-Droid builds remain unchanged.
- **APK footprint:** In Stage 1 CI (`arm64-v8a` phone debug APK), uncompressed 16 KB-aligned `libggml-opencl.so` (embedding OpenCL C kernel sources rather than precompiled SPIR-V binaries) adds **4.10 MB** (`APK` grows from `73.93 MB` to `78.04 MB`; `lib/arm64-v8a` total grows from `59.46 MB` to `63.58 MB`).
- **First-run shader compilation on Adreno:** The first Adreno OpenCL model load incurs on-device OpenCL C JIT compilation, which is amortized across subsequent launches via the app-private kernel cache.
- **No unmeasured performance claims:** Physical on-device Adreno OpenCL vs Vulkan vs CPU+KleidiAI throughput, TTFT, RSS, and thermal measurements on Snapdragon 8 Gen 3 / 8 Elite / 8 Elite Gen 5 remain to be collected on real hardware (at least one Snapdragon 8 Gen 3/8 Elite smoke check is recommended before promoting OpenCL beyond experimental opt-in).

## Alternatives considered

- **Allow OpenCL on all Android GPUs (including Mali/Immortalis and older Adreno A6x/710–740):** Rejected; `ggml-opencl` on Android is engineered and validated around Qualcomm Adreno 750/8xx OpenCL 3.0 subgroup extensions, while Arm Mali/Immortalis and Samsung Xclipse are better served by Vulkan ([ADR 0051](0051-opt-in-vulkan-gpu-backend.md)) and CPU+KleidiAI ([ADR 0049](0049-offline-arm-kleidiai.md)).
- **Enable proprietary Qualcomm binary kernels (`GGML_OPENCL_USE_ADRENO_BIN_KERNELS=ON`):** Rejected; violates Hanami's FOSS/reproducible-source policy and targets Windows-on-ARM64 DLLs rather than Android.
- **Package `libOpenCL.so` inside the APK:** Rejected; shipping an ICD loader inside `lib/arm64-v8a/` shadows Qualcomm's `/vendor/lib64/libOpenCL.so` on Android and breaks vendor GPU access.
- **Link `libggml-opencl.so` or `libOpenCL.so` eagerly from the main JNI library:** Rejected; breaks startup on every device without vendor `libOpenCL.so` and exposes CPU-only users to vendor driver crashes.
