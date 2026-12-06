# ADR 0053 — Targeted 4-APK ARM64 GitHub Releases with Baseline Fallback

- Status: Accepted
- Date: 2026-12-06
- Related: [#386](https://github.com/NotCherry/LFM3Pocket/pull/386), [ADR 0037](0037-release-on-merge-keep-five.md), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md), [ADR 0052](0052-opt-in-adreno-opencl-backend.md), [`RELEASING.md`](../RELEASING.md)

## Context

Under [ADR 0037](0037-release-on-merge-keep-five.md), each non-docs push to `main` published a single universal `arm64-v8a` APK. Under [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md), and [ADR 0052](0052-opt-in-adreno-opencl-backend.md), that universal APK grew to ~57–60 MB because it bundles all three curated dynamic CPU variants (`8.0_1`, `8.2_2`, `8.6_1`) plus both opt-in GPU backend plugins (`libggml-vulkan.so` and `libggml-opencl.so`).

Users sideloading via GitHub Releases or Obtainium asked for leaner device-targeted APKs (e.g., CPU-only devices that never use Vulkan/OpenCL, midrange ARMv8.2 devices that never use `armv8.6_1`, and flagship ARMv8.6/v9 devices that never use `armv8.2_2`), while keeping the default universal Obtainium regex (`Hanami-v.*-arm64-v8a\.apk`) uninterrupted.

## Decision

1. **Publish 4 targeted `arm64-v8a` release APKs per versioned tag** (all sharing `applicationId = dev.notcherry.hanami`, same signing key, and `.sha256` sidecars):
   - `Hanami-v<ver>-arm64-v8a.apk` — **Universal (default / Obtainium recommended):** all 3 curated CPU variants (`8.6_1`, `8.2_2`, `8.0_1`) + KleidiAI + opt-in Vulkan + opt-in Adreno OpenCL.
   - `Hanami-v<ver>-arm64-v8.6-i8mm-gpu.apk` — **Flagship + GPU:** `8.6_1` (`i8mm` + KleidiAI) + `8.0_1` safety fallback + opt-in Vulkan + opt-in Adreno OpenCL. Named `-gpu` (not `-vulkan`) because it ships both GPU plugins.
   - `Hanami-v<ver>-arm64-v8a-cpu.apk` — **Lean Universal CPU-only:** all 3 curated CPU variants (`8.6_1`, `8.2_2`, `8.0_1`) + KleidiAI, without `libggml-vulkan.so` or `libggml-opencl.so` (verified via `--forbid-vulkan --forbid-opencl`).
   - `Hanami-v<ver>-arm64-v8.2-dotprod.apk` — **Midrange CPU-only:** `8.2_2` (`fp16+dotprod` + KleidiAI) + `8.0_1` safety fallback, without GPU plugins (`--forbid-vulkan --forbid-opencl`).
2. **Always keep `android_armv8.0_1` as a baseline CPU fallback safety net** (amending [ADR 0048](0048-dynamic-arm64-cpu-variants.md) from "always all 3 variants" to "target variant(s) plus mandatory `android_armv8.0_1` baseline"):
   - Single-variant APKs without `8.0_1` would fail to register any CPU backend (`available=false`) if a user picked the wrong Obtainium regex on a device lacking `i8mm` or `dotprod` (e.g., Cortex-A53/A73).
   - Keeping `libggml-cpu-android_armv8.0_1.so` (~1.5 MB) guarantees `backend_loader.h` always has a working NEON fallback while flagship (`8.6_1`) and midrange (`8.2_2`) devices still select their optimal fast path first.
3. **Fail-closed release publishing (conscious tradeoff vs [ADR 0037](0037-release-on-merge-keep-five.md)):**
   - All 4 target APKs must build and pass every verification gate (`dizione`, `Cactus`, CPU variants + KleidiAI + GPU require/forbid, Android 12–17 compat + 16 KB alignment, R8 JNI keeps) before the `v*` tag is created and the release is published.
   - Tradeoff: a regression in any of the 4 targets blocks publishing the release (including the universal APK) until fixed, rather than publishing a partial release that would leave Obtainium users on non-universal filters stuck on an older version.
   - To keep CI fast and within `timeout-minutes: 90`, the job groups GPU-enabled targets before CPU-only targets to maximize `ccache` reuse, normalizes Gradle/CMake GPU booleans identically, and explicitly passes `-DGGML_VULKAN=ON/OFF` and `-DGGML_OPENCL=ON/OFF` to prevent stale `CMakeCache` leaks.

## Consequences

- Existing Obtainium users matching `Hanami-v.*-arm64-v8a\.apk` continue receiving the universal APK with zero breakage.
- CPU-only builds save ~18–21 MB per download while preserving identical runtime features (Settings hides unavailable GPU backends automatically).
- Misconfigured Obtainium target filters degrade gracefully to `android_armv8.0_1` instead of bricking model loading; users can verify their active ISA in **Settings → Diagnostics** (`cpu_backend=...`, `hasI8mm`).
- Release asset filenames become a public Obtainium regex contract; keep them stable once shipped.

## Alternatives considered

- **Single-variant APKs without `android_armv8.0_1`:** Rejected. Saves only ~1.5 MB while causing unrecoverable CPU backend load failure on mismatched hardware.
- **Publish universal APK even if secondary targets fail:** Rejected. Would create version skew across Obtainium filters on the same `v*` tag.
- **Google Play App Bundles (`.aab`):** Not applicable to direct GitHub / Obtainium / F-Droid sideload distribution.
