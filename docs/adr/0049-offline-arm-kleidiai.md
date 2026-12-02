# ADR 0049 — Offline-vendored Arm KleidiAI micro-kernels (`GGML_CPU_KLEIDIAI`)

- Status: Accepted
- Date: 2026-12-02
- Related: [#376](https://github.com/NotCherry/LFM3Pocket/pull/376), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [`PERF_ARM64.md`](../PERF_ARM64.md), [`RELEASING.md`](../RELEASING.md)

## Context

Under [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), `GGML_CPU_KLEIDIAI` was kept `OFF` because upstream `llama.cpp` fetches Arm KleidiAI dynamically during CMake configure via `FetchContent`, breaking offline and F-Droid builds.

With [ADR 0048](0048-dynamic-arm64-cpu-variants.md) shipping dynamic `arm64-v8a` CPU backend variants (`android_armv8.6_1`, `android_armv8.2_2`, `android_armv8.0_1`), enabling Arm KleidiAI unlocks hand-tuned Arm assembly micro-kernels for `Q4_0`, `Q4_K`, `Q8_0`, `Q6_K`, and `F32`/`F16` GEMM/GEMV across both `DOTPROD` and `I8MM` SoCs — and establishes the exact kernel library required for SME/SME2 in the next toolchain milestone.

## Decision

1. **Pinned, SHA-256-verified offline source fetch (zero network access in CMake):**
   - Pin the Arm KleidiAI release tag (`v1.32.0`, matching pinned `llama.cpp`) in `vendor/KLEIDIAI_TAG` and its SHA-256 in `vendor/KLEIDIAI_SHA256`.
   - Provide `scripts/fetch-kleidiai.sh` (with `curl --retry 3 --retry-delay 2`) to download, verify SHA-256, and unpack into `third_party/kleidiai/`.
   - Strip KleidiAI's bundled `third_party/*.zip` test/benchmark archives (~37 MB; unused because `KLEIDIAI_BUILD_TESTS/BENCHMARK=OFF`) during extraction so CI caches stay small and F-Droid's binary scanner passes cleanly.
   - In `app/src/main/cpp/CMakeLists.txt` (for `arm64-v8a` only), when `third_party/kleidiai/CMakeLists.txt` is present, set per-dependency `FETCHCONTENT_SOURCE_DIR_KLEIDIAI` and `FETCHCONTENT_UPDATES_DISCONNECTED_KLEIDIAI=ON` and enable `GGML_CPU_KLEIDIAI=ON`. When absent, unset both cache variables and fall back to `GGML_CPU_KLEIDIAI=OFF` unless `HANAMI_REQUIRE_KLEIDIAI=ON` (enforced in ARM64 CI and `release.yml`). `x86_64` `smoke` builds keep `GGML_CPU_KLEIDIAI=OFF`.
2. **F-Droid parity & Apache-2.0 attribution:**
   - Run `bash ../scripts/fetch-kleidiai.sh` in `docs/fdroid/dev.notcherry.hanami.yml` `prebuild` (with `scandelete: third_party/kleidiai/third_party`) so F-Droid compiles KleidiAI from audited source alongside `llama.cpp`.
   - Bundle `licenses/kleidiai/KLEIDIAI-NOTICE.md` and `licenses/kleidiai/KLEIDIAI-Apache-2.0.txt` into APK assets (`app/build.gradle`, collision-free alongside `licenses/cactus/`).
3. **Runtime feature gating & unambiguous diagnostics:**
   - KleidiAI's `init_kleidiai_context()` detects `DOTPROD`, `I8MM`, `SME`, and `SME2` via `getauxval(AT_HWCAP)` / `AT_HWCAP2` at runtime (dispatching SME/SME2 `.S` micro-kernels directly inside `android_armv8.6_1` without needing `+sve`) and stays a no-op (`CPU_FEATURE_NONE`) on legacy ARMv8.0-A CPUs.
   - `NativeBridge.nativeBuildInfo()` reports runtime-aware status via `format_kleidiai_status()` (`kleidiai=active(sme2)`, `kleidiai=active(sme)`, `kleidiai=active(i8mm)`, `kleidiai=active(dotprod)`, `kleidiai=compiled(inactive:armv8.0)`, or `kleidiai=off`) instead of a misleading compile-time flag on ARMv8.0.
   - Enforce linking in CI and release APKs via `.github/scripts/assert-cpu-variants-in-apk.py --require-kleidiai` (verifying `CPU_KLEIDIAI` in `libggml-cpu-android_armv8.2_2.so` and `libggml-cpu-android_armv8.6_1.so`).

## Consequences

- **APK size & build time (measured in CI run `46883019846`):**
  - Debug APK grew by **`+0.61 MB`** (`46.74 MB` → `47.35 MB`; `lib/arm64-v8a` `32.28 MB` → `32.90 MB`, `~+0.21 MB` per CPU variant).
  - Cold KleidiAI CI ARM64 build time was `7m00s` (with `third_party/kleidiai` cached cleanly across runs).
- **Weight-repacking RSS risk on 6 GB devices (e.g., RMX2170):**
  - KleidiAI registers the `CPU_KLEIDIAI` extra buffer type to repack eligible `Q4_0`/`Q4_K`/`Q8_0`/`Q6_K` weights during model load. On tight-RAM 6 GB phones, repacked buffers can change peak RSS compared to baseline `CPU_REPACK` and must be verified with on-device LFM3 `Q4_K_M` peak RSS + `mmproj` image/audio parity (`ggml-org/llama.cpp#31104`).
- **Incremental CMake cache caveat:**
  - Running `scripts/fetch-kleidiai.sh` after an earlier Gradle configure without KleidiAI requires cleaning `app/.cxx` (`gradle :app:clean`) so CMake re-detects `third_party/kleidiai`.
- **Clean rollback path:**
  - Local / release builds can disable KleidiAI instantaneously without code changes by omitting `third_party/kleidiai` with `HANAMI_REQUIRE_KLEIDIAI=OFF`, or by reverting [#376](https://github.com/NotCherry/LFM3Pocket/pull/376).

## Alternatives considered

- **Leaving `GGML_CPU_KLEIDIAI=OFF` permanently:** Avoids a third-party source archive but leaves `Q4_0`/`Q8_0`/`Q6_K`/`Q4_K` micro-kernel speedups and future SME/SME2 acceleration unused.
- **Letting CMake `FetchContent` download from GitHub at configure time:** Breaks offline builds, F-Droid buildservers, and SHA-256 verification.
- **Committing KleidiAI sources directly into git:** Bloats the repository with hundreds of assembly/C files that are cleanly fetched and verified on demand via `vendor/KLEIDIAI_TAG` + `vendor/KLEIDIAI_SHA256`.
