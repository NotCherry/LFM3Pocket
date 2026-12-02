# ADR 0048 — Dynamic multi-variant ARM64 CPU backends (`GGML_BACKEND_DL`)

- Status: Accepted
- Date: 2026-12-02
- Related: [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)

## Context

Under [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), Hanami shipped a single static `liblfm3pocket.so` compiled with `-march=armv8.2-a+fp16+dotprod`. That created two growing limitations across Android hardware:

1. **Modern ARMv8.6-A / ARMv9 SoCs left significant prefill speed on the table:** Devices with `FEAT_I8MM` (`smmla`, `q4_K_8x8_q8_K`, `q6_K_8x8_q8_K`) — such as POCO X8 Pro Max (MediaTek Dimensity 9500s / `MT6991Z`), Snapdragon 8 Gen 1–3 / 8 Elite, Dimensity 8xxx/9xxx, Exynos 2200–2500, and Google Tensor G3–G5 — could not execute ggml's `i8mm` quantized matrix-multiply kernels.
2. **Legacy ARMv8.0-A devices (e.g., older Nokia phones, Cortex-A53/A57/A72/A73) were blocked from loading models:** Because `liblfm3pocket.so` and `ggml-cpu` were compiled with ARMv8.2-A instructions, Java had to refuse model loads whenever `asimddp` or `asimdhp` was absent to prevent `SIGILL`.

At the same time, blindly enabling all upstream Android CPU variants via `ggml_backend_load_all_from_path()` has two production pitfalls on Android:

- **SVE2 128-bit prefill trap (`ggml-org/llama.cpp#29884`):** On 128-bit SVE2 mobile SoCs (including MediaTek `MT6991`), `libggml-cpu-android_armv9.0_1.so` (SVE2) runs prefill ~2× slower than `libggml-cpu-android_armv8.6_1.so` (`i8mm` NEON).
- **16 KB page alignment & `extractNativeLibs=false` ([ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)):** With `useLegacyPackaging false`, `.so` libraries remain uncompressed and 16 KB-aligned inside the APK rather than extracted to `nativeLibraryDir`, so directory-scanning `ggml_backend_load_all_from_path(nativeLibraryDir)` finds nothing.

## Decision

1. **Dynamic multi-variant `ggml-cpu` for `arm64-v8a` only:**
   - Enable `BUILD_SHARED_LIBS=ON`, `GGML_BACKEND_DL=ON`, and `GGML_CPU_ALL_VARIANTS=ON` in `app/src/main/cpp/CMakeLists.txt` for `arm64-v8a`, while keeping `x86_64` (`smoke` emulator flavor) statically linked for fast deterministic CI.
   - Package **only** three curated CPU backend variants into `lib/arm64-v8a/`:
     1. `libggml-cpu-android_armv8.6_1.so` (`armv8.6-a+fp16+dotprod+i8mm`)
     2. `libggml-cpu-android_armv8.2_2.so` (`armv8.2-a+fp16+dotprod`)
     3. `libggml-cpu-android_armv8.0_1.so` (`armv8.0-a` NEON baseline)
   - Explicitly exclude `libggml-cpu-android_armv9.0_1.so` (SVE2 regression `#29884`), deferred SME variants (`android_armv9.2_1` / `android_armv9.2_2`, planned after NDK r28/r29 + KleidiAI), and redundant `android_armv8.2_1` from both CMake's staging directory and AGP `packaging.jniLibs.excludes`.
2. **Explicit bare-soname priority loader (`app/src/main/cpp/backend_loader.h`):**
   - Load CPU backends once before `llama_backend_init()` via `ggml_backend_load(soname)` in strict descending order (`android_armv8.6_1` → `android_armv8.2_2` → `android_armv8.0_1`).
   - Android's bionic dynamic linker resolves bare sonames straight from the uncompressed 16 KB-aligned APK zip under `extractNativeLibs=false`. Each backend's `-fno-lto` `ggml_backend_score()` checks `getauxval(AT_HWCAP)` / `AT_HWCAP2` and cleanly returns `0` when unsupported.
   - Only if every bare soname fails (e.g., an OEM linker namespace quirk) does the loader retry the same priority order prefixed with `dladdr` directory of `liblfm3pocket.so`.
3. **Baseline `arm64-v8a` for `liblfm3pocket.so` and unversioned SONAMEs:**
   - Remove `-march=armv8.2-a+fp16+dotprod` from `lfm3pocket` so JNI glue runs cleanly on ARMv8.0-A phones without `SIGILL`.
   - Clear `VERSION` / `SOVERSION` on all shared targets (`ggml-base`, `ggml`, `llama`, `mtmd`, and backend modules) and apply global `-Wl,-z,max-page-size=16384` so every packaged `.so` has unversioned `DT_SONAME`/`DT_NEEDED` and 16 KB `PT_LOAD` alignment.
   - Remove the ARMv8.2 hard load block in `NativeInferenceEngine.supportsPhoneNativeKernels()` (keeping `CpuTopology.hasDotProd()` for Cactus Whistle STT and adding `CpuTopology.hasI8mm()` for diagnostics).
4. **CI & Release APK guards:**
   - Enforce variant inventory, absence of `android_armv9.0_1`, and unversioned `DT_NEEDED` via `.github/scripts/assert-cpu-variants-in-apk.py` (with `--self-test`), plus host C++ unit tests in `app/src/test/cpp/backend_loader_test.cpp`.

## Consequences

- **POCO X8 Pro Max (`MT6991Z`), Snapdragon 8 Gen 1–3 / 8 Elite, Dimensity 8xxx/9xxx, Exynos 2200–2500, Tensor G3–G5** dynamically load `android_armv8.6_1` (`i8mm`), unlocking `smmla` prefill acceleration while avoiding the SVE2 prefill trap.
- **RMX2170 (`SD 720G`) and ARMv8.2-A devices** load `android_armv8.2_2` (`fp16+dotprod`), preserving existing performance.
- **Legacy ARMv8.0-A devices (older Nokia / Cortex-A53–A73)** load `android_armv8.0_1` and can run models offline instead of hitting a load block.
- **APK size** increases modestly (three `libggml-cpu-android_*.so` plugins + shared `libllama`/`libmtmd`/`libggml`/`libggml-base`), while remaining 100% offline/F-Droid reproducible and 16 KB page-size compliant.
- `NativeBridge.nativeBuildInfo()` and `Settings → Run speed test` report the exact runtime-selected CPU backend variant (`cpu_backend=android_armv8.6_1`, `android_armv8.2_2`, or `android_armv8.0_1`).

## Alternatives considered

- **Static single binary with `armv8.6-a+i8mm`:** Breaks all ARMv8.0 and ARMv8.2 devices (including RMX2170) with `SIGILL`.
- **Shipping all upstream `GGML_CPU_ALL_VARIANTS` with `ggml_backend_load_all()`:** Fails under `extractNativeLibs=false` without custom APK extraction, bloats the APK with 7 CPU `.so` copies, and triggers the ~2× SVE2 prefill regression (`#29884`) on 128-bit VL ARMv9 SoCs.
- **Per-ISA flavor APKs:** Fragments GitHub Releases and Obtainium tracking (`Hanami-v.*-arm64-v8a.apk`) and complicates sideloading.
