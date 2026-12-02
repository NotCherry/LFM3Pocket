# ADR 0050 — Android NDK r29 (`29.0.14206865`) and `llama.cpp b12927` toolchain upgrade

- Status: Accepted
- Date: 2026-12-02
- Related: [#378](https://github.com/NotCherry/LFM3Pocket/pull/378), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0049](0049-offline-arm-kleidiai.md), [`PERF_ARM64.md`](../PERF_ARM64.md), [`RELEASING.md`](../RELEASING.md)

## Context

Hanami previously pinned Android NDK `27.2.12479018` (r27c, Clang 18) and `llama.cpp v0.8.0` (`8642541b255bfb5dc39cd351a178be09013a55d6`, 2026-10-28). Between `v0.8.0` and `b12927` (`76500211950d5337bc5750df4dd98e8584ed1384`, 2026-12-02, +967 commits), upstream `ggml-org/llama.cpp` moved its own official Android ARM64 CI (`build-android.yml`) to Android NDK r29 (`29.0.14206865`, Clang 21) and landed several ARM64 and LFM3-relevant improvements:

- `#32142`: ARMv8.0 64-bit `Q4_0`/`Q8_0` repack kernels (no `dotprod` required), benefiting legacy ARMv8.0 devices on `android_armv8.0_1`.
- `#33387`: LFM3 `prism.hadamard` folded-weight support.
- `#32605`: treats KleidiAI sources as vendored (eliminating third-party compiler warning noise).
- `#32962`: ARM CPU model-load crash fix.
- `#31429`: unified TTS voice selection via `mtmd_gen_audio_get_voice()` voice bitmaps passed through `mtmd_helper_gen_audio_inp::speaker_ref`.

Because changing the NDK changes Clang code generation across every native library (noted in [`RELEASING.md`](../RELEASING.md)) and jumping +967 upstream commits carries regression risk, this ADR records the rationale, measured CI impact, runtime SME caveats, and independent rollback paths.

## Decision

1. **Upgrade Android NDK to r29 (`29.0.14206865`, Clang 21):**
   - Pin `29.0.14206865` consistently across `app/build.gradle`, `.github/workflows/build-apk.yml`, `.github/workflows/release.yml` (including `CCACHE_COMPILERCHECK` and `ccache` keys), `docs/fdroid/dev.notcherry.hanami.yml`, `docs/RELEASING.md`, and `README.md`.
2. **Bump pinned `llama.cpp` to `b12927` (`76500211950d5337bc5750df4dd98e8584ed1384`):**
   - Update `vendor/LLAMA_CPP_COMMIT` and inject its short revision into `lfm3pocket` from CMake (`HANAMI_LLAMA_CPP_REV`) so `NativeBridge.nativeBuildInfo()` stays in sync automatically without a second hardcoded version string.
   - Migrate `generateSpeechUtf8` in `app/src/main/cpp/native.cpp` from the removed `inp.voice` field to RAII `mtmd_gen_audio_get_voice()` / `inp.speaker_ref` (with default voice `0` fallback when `audio_info.n_voices > 0`).
   - Keep `vendor/KLEIDIAI_TAG` at `v1.32.0` (`MD5=05f1953428ffe8e8c7f585dc6d508887`), matching `b12927`'s `ggml/src/ggml-cpu/CMakeLists.txt`.
3. **Keep curated 3-variant CPU ladder and separate KleidiAI vs hardware SME diagnostics:**
   - Continue excluding `android_armv9.2_1` and `android_armv9.2_2` (see amended [ADR 0048](0048-dynamic-arm64-cpu-variants.md)): `ggml-cpu` has zero native SME kernels outside KleidiAI, while `9.2_1`/`9.2_2` compile `+sve` (hypothesized to risk 128-bit SVE prefill overhead on mobile cores; to be verified on SME hardware) and would add a 4th CPU backend `.so`.
   - Separate `kleidiai=active(...)` (derived from runtime `AT_HWCAP` / `AT_HWCAP2` `DOTPROD`/`I8MM`) from `hw_sme=...` (`none`, `sme(q8+f32-only)`, `sme2`, or `*(disabled-by-env)` when `GGML_KLEIDIAI_SME=0`) in `backend_loader.h` / `nativeBuildInfo()`, and add `hasSme()` / `hasSme2()` to `CpuTopology.cpuIsaSummary()`.

## Consequences

- **Measured CI APK & library delta (Stage 1 CI run `46908579080` vs PR #376 run `46895517448`):**
  - Phone debug APK: `47.35 MB` → `48.82 MB` (`+1.47 MB`); `lib/arm64-v8a` total: `32.90 MB` → `34.37 MB` (`libllama.so` `3.75→4.32 MB`, `libmtmd.so` `1.54→2.18 MB`, `libggml-base.so` `0.71→0.74 MB`, `libggml-cpu-android_armv8.0_1.so=1.11 MB`, `8.2_2.so=1.12 MB`, `8.6_1.so=1.14 MB`).
  - Full Stage 1 CI (NDK r29 + `b12927` ARM64 build with `--require-kleidiai`, R8 release minification, `x86_64` emulator assembly, and all 3 deep E2E shards) passed green.
- **Unmeasured on-device risks (must be verified on physical hardware before claiming speed wins):**
  - Clang 18 → Clang 21 codegen and +967 `llama.cpp` commits can shift tok/s and peak RSS on real devices (`RMX2170`, `POCO X8 Pro Max`); on-device `Settings → Run speed test` and peak RSS comparison remain required.
  - **Android KleidiAI SME `thread cap=1` caveat:** In `b12927`, `init_kleidiai_context()` auto-enables SME/SME2 whenever `AT_HWCAP2` advertises `HWCAP2_SME`. On Android, if `/sys/devices/system/cpu/cpu*/regs/identification/smidr_el1` is unreadable (SELinux), KleidiAI falls back to a conservative `SME thread cap=1`, which can underperform multi-threaded NEON `i8mm` across all big cores. Furthermore, base SME without SME2 (e.g., Snapdragon 8 Elite Gen 5) only accelerates `Q8_0`/`F32` in KleidiAI (`Q4_K`/`Q4_0` require `SME2`). `GGML_KLEIDIAI_SME=0` acts as an emergency runtime kill switch (`GGML_KLEIDIAI_SME=N` overrides SMCU thread cap for benchmarking).
- **Rollback & bisection plan:**
  - **Full rollback:** revert [#378](https://github.com/NotCherry/LFM3Pocket/pull/378) to restore NDK `27.2.12479018` + `llama.cpp v0.8.0` (`8642541b255b`) + `inp.voice`.
  - **Bisect NDK vs `llama.cpp` independently:** if a physical device shows a regression, either (a) revert only the NDK version (`29.0.14206865` → `27.2.12479018`) while keeping `llama.cpp b12927`, or (b) revert only `vendor/LLAMA_CPP_COMMIT` (`76500211950d` → `8642541b255b`) and the `#31429` voice call site while keeping NDK r29.

## Alternatives considered

- **Staying on NDK r27c (`27.2.12479018`) and `llama.cpp v0.8.0`:** Avoids toolchain churn, but drifts from upstream `llama.cpp`'s tested Android NDK (`29.0.14206865`), misses `#32142` ARMv8.0 repack kernels and `#33387` LFM3 folded-weight support, and delays Clang 21 / r29 compatibility testing.
- **Shipping `libggml-cpu-android_armv9.2_1.so` as a 4th CPU backend:** Adds another `~1.1 MB` `.so` (matching current variant sizes `1.11–1.14 MB`) with zero native `ggml-cpu` SME kernels while introducing `+sve` codegen on 128-bit SVE mobile cores.
