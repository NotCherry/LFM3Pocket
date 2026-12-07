# ADR 0048 — Dynamic multi-variant ARM64 CPU backends (`GGML_BACKEND_DL`)

- Status: Accepted
- Date: 2026-12-02
- Related: [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0049](0049-offline-arm-kleidiai.md), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md), [ADR 0052](0052-opt-in-adreno-opencl-backend.md), [ADR 0053](0053-targeted-arm64-release-apks.md)
- Amended: 2026-12-02 ([#378](https://github.com/NotCherry/LFM3Pocket/pull/378) recorded `android_armv9.2_1`/`9.2_2` exclusion findings on `llama.cpp b12927` and added `hasSme()`/`hasSme2()` diagnostics)
- Amended: 2026-12-06 ([#386](https://github.com/NotCherry/LFM3Pocket/pull/386) / [ADR 0053](0053-targeted-arm64-release-apks.md): targeted release APKs may trim unselected fast CPU variants while keeping `android_armv8.0_1` as a mandatory baseline fallback)
- Amended: 2026-12-07 ([#396](https://github.com/NotCherry/LFM3Pocket/pull/396), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md), [ADR 0052](0052-opt-in-adreno-opencl-backend.md): the startup Vulkan probe in decision 2 is superseded; a GPU plugin opens only when that backend is selected for a model load)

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
   - A universal or lean-CPU release packages all three. A targeted release may omit an unselected fast variant and always keeps `android_armv8.0_1` ([ADR 0053](0053-targeted-arm64-release-apks.md)).
   - Explicitly exclude `libggml-cpu-android_armv9.0_1.so` (SVE2 regression `#29884`), `android_armv9.2_1` / `android_armv9.2_2` (`ggml-cpu` itself contains zero native SME kernels outside KleidiAI, which already probes `AT_HWCAP2` at runtime inside `android_armv8.6_1`; moreover `9.2_1` compiles `+sve` — hypothesized to risk similar 128-bit SVE prefill overhead as `#29884`'s SVE2 finding, pending direct measurement on SME hardware — and would add a 4th CPU `.so`; re-evaluate if upstream adds native `ggml-cpu` SME kernels or a `NOSVE` Android variant), and redundant `android_armv8.2_1` from both CMake's staging directory and AGP `packaging.jniLibs.excludes`.
2. **Explicit bare-soname priority loader (`app/src/main/cpp/backend_loader.h`):**
   - Load CPU backends once before `llama_backend_init()` via `ggml_backend_load(soname)` in strict descending order (`android_armv8.6_1` → `android_armv8.2_2` → `android_armv8.0_1`).
   - Android's bionic dynamic linker resolves bare sonames straight from the uncompressed 16 KB-aligned APK zip under `extractNativeLibs=false`. Each backend's `-fno-lto` `ggml_backend_score()` checks `getauxval(AT_HWCAP)` / `AT_HWCAP2` and cleanly returns `0` when unsupported.
   - Only if every bare soname fails (e.g., an OEM linker namespace quirk) does the loader retry the same priority order prefixed with `dladdr` directory of `liblfm3pocket.so`, recording `dir_prefix` and `dlerror()` for `Settings → Diagnostics`.
   - ~~When built with opt-in `HANAMI_GGML_VULKAN=ON` under `GGML_BACKEND_DL=ON`, the loader also probes `libggml-vulkan.so` before `llama_backend_init()`, falling back silently to CPU if unavailable, and reports `vulkan-optin(active)` versus `vulkan-optin(cpu-fallback)`.~~ Superseded by [ADR 0051](0051-opt-in-vulkan-gpu-backend.md) and [ADR 0052](0052-opt-in-adreno-opencl-backend.md). GPU plugins stay closed at startup. A model load opens only the backend the user selected. CPU-only loads open neither plugin.
3. **Baseline `arm64-v8a` for `liblfm3pocket.so` and unversioned SONAMEs:**
   - Remove `-march=armv8.2-a+fp16+dotprod` from `lfm3pocket` so JNI glue runs cleanly on ARMv8.0-A phones without `SIGILL`. (Statically linked `libcactus.a` is independently gated behind `AT_HWCAP & HWCAP_ASIMDDP` in both `CactusWhistleBridge` and `cactus_whistle_jni.cpp` and carries its own internal `g_dotprod` runtime gate.)
   - Clear `VERSION` / `SOVERSION` on all shared targets (`ggml-base`, `ggml`, `llama`, `mtmd`, and backend modules) and apply global `-Wl,-z,max-page-size=16384` so every packaged `.so` has unversioned `DT_SONAME`/`DT_NEEDED` and 16 KB `PT_LOAD` alignment.
   - Wire `NativeInferenceEngine.supportsPhoneNativeKernels()` to probe `NativeBridge.nativeBuildInfo()` for `cpu_backend=unavailable`, allowing all `arm64-v8a` devices when a backend loads while surfacing an actionable backend-load error if none loads. Wire `CpuTopology.hasI8mm()` / `hasSme()` / `hasSme2()` (via `CpuTopology.cpuIsaSummary()`) into `DiagnosticsReportBuilder` so hardware ISA flags can be compared directly against the selected `cpu_backend`, `kleidiai=...`, and `hw_sme=...`.
4. **CI & Release APK guards:**
   - Enforce variant inventory, absence of `android_armv9.0_1` / `9.2_1` / `9.2_2`, unversioned `DT_NEEDED`, and per-library size telemetry via `.github/scripts/assert-cpu-variants-in-apk.py` (with `--self-test`), plus host C++ unit tests in `app/src/test/cpp/backend_loader_test.cpp`.

## Consequences

- **Snapdragon 8 Elite Gen 5 (`HWCAP2_SME`) and Dimensity 9500 / Arm C1 (`HWCAP2_SME | HWCAP2_SME2`)** load `android_armv8.6_1` while KleidiAI probes `AT_HWCAP2` at runtime (`hw_sme=sme(q8+f32-only)` / `hw_sme=sme2`; on-device SME throughput vs `GGML_KLEIDIAI_SME=0` pending measurement, see [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md)).
- **POCO X8 Pro Max (`MT6991Z`), Snapdragon 8 Gen 1–3 / 8 Elite, Dimensity 8xxx/9xxx, Exynos 2200–2500, Tensor G3–G5** dynamically load `android_armv8.6_1` (`i8mm`), unlocking `smmla` prefill acceleration while avoiding the SVE2 prefill trap.
- **RMX2170 (`SD 720G`) and ARMv8.2-A devices** load `android_armv8.2_2` (`fp16+dotprod`), preserving existing performance.
- **Legacy ARMv8.0-A devices (older Nokia / Cortex-A53–A73)** load `android_armv8.0_1` (now including `llama.cpp#32142` ARMv8.0 Q4_0/Q8_0 repack kernels in `b12927`) and can run models offline instead of hitting a load block.
- **Intentional `android_armv8.2_1` omission trade-off:** Any hypothetical ARMv8.2 CPU exposing `asimddp` without vector `asimdhp` falls back to `android_armv8.0_1` (losing `sdot`). This is accepted to avoid shipping a 4th CPU `.so` because mainstream Android ARMv8.2+DOTPROD SoCs (Cortex-A55/A75/A76 and newer) implement both `asimddp` and `asimdhp`.
- **CI build time & APK size trade-off:** Using upstream `GGML_CPU_ALL_VARIANTS=ON` compiles all 7 upstream Android targets on `arm64-v8a` (packaging only the 3 curated `.so` files), raising cold-ccache `Build ARM64 debug APK` CI time from `5m34s` to `7m34s` (`+2m00s`). Baseline `v0.25.0` release APK was `34.0 MB`; `BUILD_SHARED_LIBS=ON` disables cross-library `--gc-sections` and adds 3 `libggml-cpu-android_*.so` plugins (exact measured `APK` and `lib/arm64-v8a/` breakdown is logged on every CI/release run by `assert-cpu-variants-in-apk.py`), while staying 100% offline/F-Droid reproducible and 16 KB page-size compliant.
- `NativeBridge.nativeBuildInfo()`, `Settings → Diagnostics` (`CPU ISA` + `Native build`), and `Settings → Run speed test` report both hardware ISA flags and the exact runtime-selected CPU backend variant (`cpu_backend=android_armv8.6_1`, `android_armv8.2_2`, or `android_armv8.0_1`).

## Alternatives considered

- **Static single binary with `armv8.6-a+i8mm`:** Breaks all ARMv8.0 and ARMv8.2 devices (including RMX2170) with `SIGILL`.
- **Shipping all upstream `GGML_CPU_ALL_VARIANTS` with `ggml_backend_load_all()`:** Fails under `extractNativeLibs=false` without custom APK extraction, bloats the APK with 7 CPU `.so` copies, and triggers the ~2× SVE2 prefill regression (`#29884`) on 128-bit VL ARMv9 SoCs.
- **Per-ISA flavor APKs:** Fragments GitHub Releases and Obtainium tracking (`Hanami-v.*-arm64-v8a.apk`) and complicates sideloading.
