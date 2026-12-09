# ADR 0001 — arm64 DOTPROD kernels and text KV residency

- Status: Accepted (§1–§2 superseded by [ADR 0048](0048-dynamic-arm64-cpu-variants.md))
- Date: 2026-11-16
- PR: #172
- Amended: 2026-11-29 ([#347](https://github.com/NotCherry/LFM3Pocket/pull/347) decoupled `n_threads_batch` for prompt prefill while keeping single-token decode and `ngram-mod` draft verification on decode threads)
- Amended: 2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365) raised phone `arm64-v8a` ISA to `armv8.2-a+fp16+dotprod` with `asimdhp` runtime gate; attached persistent big-core `ggml_threadpool`s; capped `n_batch`/`n_ubatch` at `512`; added single bounded SWA system-prompt KV checkpoint; refined 2-cluster prefill cap to `fast_cores <= 2`)
- Amended: 2026-12-01 ([#370](https://github.com/NotCherry/LFM3Pocket/pull/370), [#372](https://github.com/NotCherry/LFM3Pocket/pull/372): gated speculative background KV pre-warming behind memory headroom, trim cooldown, and active tool-mode likelihood; prioritized memory stability over cold Turn-1 TTFT on tight-RAM devices)
- Amended: 2026-12-02 ([#374](https://github.com/NotCherry/LFM3Pocket/pull/374): upgraded topology detection to a 3-tier classifier — MIDR, EAS `cpu_capacity`, frequency fallback — over `/sys/devices/system/cpu/possible` with Java↔C++ parity tests; ordered affinity masks descending by core performance so `strict_cpu` always pins fastest cores first; pinned `MIXED` prefill exclusively to performance cores and kept `ALL_BIG` prefill at 80%/max-6 pinned to leave Android UI headroom)
- Amended: 2026-12-02 ([#376](https://github.com/NotCherry/LFM3Pocket/pull/376), [ADR 0049](0049-offline-arm-kleidiai.md): the `GGML_CPU_KLEIDIAI` `OFF` row in §1 is superseded; phone `arm64-v8a` builds enable Arm KleidiAI from a pinned, checksum-verified offline source)
- Amended: 2026-12-07 ([#396](https://github.com/NotCherry/LFM3Pocket/pull/396), [ADR 0054](0054-stacked-lossless-speculative-decoding.md): §4 draft verification is the adaptive suffix drafter and the optional neural draft model, still bound to the pinned decode threadpool)
- Related: [ADR 0045](0045-background-system-prompt-kv-prewarm.md) ([#368](https://github.com/NotCherry/LFM3Pocket/pull/368) background system-prompt KV pre-warm after model load), [ADR 0048](0048-dynamic-arm64-cpu-variants.md) (supersedes §1–§2 static arm64 ISA gate with dynamic `GGML_BACKEND_DL` variants `android_armv8.6_1` / `8.2_2` / `8.0_1`), [ADR 0049](0049-offline-arm-kleidiai.md) (offline-vendored Arm KleidiAI micro-kernels; supersedes the `GGML_CPU_KLEIDIAI` row in §1), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md) (NDK r29 + `llama.cpp b12927` toolchain & SME/SME2 diagnostics), [ADR 0051](0051-opt-in-vulkan-gpu-backend.md) (opt-in lazy-loaded Vulkan GPU backend with CPU fallback), [ADR 0054](0054-stacked-lossless-speculative-decoding.md) (speculative verification still uses the §4 decode threadpool)

## Context

Hanami ships a single `arm64-v8a` `.so` for F-Droid / reproducible builds
(`GGML_NATIVE=OFF`, no `GGML_BACKEND_DL`). PocketPal / ChatterUI (llama.rn) ship a
runtime ladder of CPU variants and pick `armv8.2-a+fp16+dotprod` (and optionally
`+i8mm`) at load time. Without an explicit `GGML_CPU_ARM_ARCH`, ggml left
`ARCH_FLAGS` empty and Hanami decoded ~2× slower than those apps on the same
Q4_K_M weights. Similarly, omitting `+fp16` disabled `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC`
(`fmla v0.8h`) and fell back to 4-wide FP32+`fcvtl` on F16 attention/KV-cache ops.

Separately, keeping a live `llama_context` across chat turns reuses the KV /
hybrid memory for shared prompt prefixes. That conflicts with the Phase-1 note in
`docs/plans/background-mode.md` that idle residency is weights only.

## Decision

### 1. Compile flags (phone `arm64-v8a`)

**Superseded by [ADR 0048](0048-dynamic-arm64-cpu-variants.md).** Phone `arm64-v8a` builds no longer ship one static library compiled for `armv8.2-a+fp16+dotprod`. The table records the flags as of [#365](https://github.com/NotCherry/LFM3Pocket/pull/365). The KleidiAI row was superseded by [ADR 0049](0049-offline-arm-kleidiai.md).

| Flag | Value | Why |
| --- | --- | --- |
| `GGML_NATIVE` | `OFF` | Required for cross-compile / F-Droid |
| `GGML_CPU_ARM_ARCH` | `armv8.2-a+fp16+dotprod` | Enables both DOTPROD (`sdot`) and 8-wide vector FP16 (`fmla v0.8h`, `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC`) on ARMv8.2-A SoCs; matches llama.rn `v8_2_dotprod` + FP16 vector kernels |
| `+i8mm` | **Omitted** | Snapdragon 720G (RMX2170) has DOTPROD + FP16 (`asimddp` + `asimdhp`), not i8mm |
| `GGML_OPENMP` | `OFF` | llama.cpp Android NDK limitation |
| `GGML_CPU_KLEIDIAI` | ~~OFF~~ → `ON` (`arm64-v8a` when `third_party/kleidiai` is present; `x86_64` smoke stays `OFF`) | ~~FetchContent breaks offline / reproducible builds~~ — superseded by [ADR 0049](0049-offline-arm-kleidiai.md) ([#376](https://github.com/NotCherry/LFM3Pocket/pull/376)): phone `arm64-v8a` enables KleidiAI from a pinned, checksum-verified offline source |
| Debug/Release `-O3` | Via `add_compile_options` on Debug, Release, and RelWithDebInfo (not `CACHE FORCE`) | Applies to ggml-cpu as well as JNI; keep NDK flags and asserts (`-DNDEBUG` not forced in Debug) |
| `n_batch` / `n_ubatch` | `<= 512` (`kMaxUbatchTokens`) | Keeps prefill activation scratch in mobile L2/L3 cache and curbs prefill RSS spikes (`trim=5/10`) |

### 2. Devices without DOTPROD or vector FP16 (`asimdhp`)

**Superseded by [ADR 0048](0048-dynamic-arm64-cpu-variants.md).** A phone without DOTPROD or vector FP16 is not refused. It loads the ARMv8.0 baseline and can run a model. The steps below are the gate [#365](https://github.com/NotCherry/LFM3Pocket/pull/365) shipped and [#375](https://github.com/NotCherry/LFM3Pocket/pull/375) removed. Load fails with a readable error only when no CPU backend loads.

The phone flavor **required** both DOTPROD (`asimddp`) and ARMv8.2-A vector FP16
arithmetic (`asimdhp`, Cortex-A75/A76 / Snapdragon 845-class and newer; every
ARMv8.2-A+DOTPROD SoC ships `asimdhp` alongside `asimddp`). Older cores
(A53/A57/A72/A73) or devices exposing only scalar `fphp` without `asimdhp` would
hit `SIGILL` inside ggml vector kernels.

They still **used the app** without crashing, by refusing the model load:

1. ~~Java checks `/proc/cpuinfo` `Features` lines by exact whole-token match for
   both `asimddp`/`dotprod` and `asimdhp` before calling into model load.~~
   Model load no longer depends on that feature check ([ADR 0048](0048-dynamic-arm64-cpu-variants.md)).
   The feature words remain diagnostics, and optional Cactus Whistle stays gated on DOTPROD.
2. ~~If either feature is missing, load fails with a clear English message instead
   of starting inference.~~ Superseded by [ADR 0048](0048-dynamic-arm64-cpu-variants.md):
   the ARMv8.0 baseline runs the model.
3. x86_64 `smoke` / emulator builds do not set `GGML_CPU_ARM_ARCH`, so CI is
   unaffected.
4. ~~A future PocketPal-style multi-`.so` ladder can widen support without changing
   this ADR’s baseline.~~ That ladder is [ADR 0048](0048-dynamic-arm64-cpu-variants.md).
   It replaced this section’s baseline.

### 3. Persistent text KV / hybrid memory

LFM2/LFM3 are **hybrid** architectures in llama.cpp (`llama_model_is_hybrid`).
Partial `llama_memory_seq_rm` can fail; on failure Hanami restores the deepest
saved partial-state checkpoint (`LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY`) before
falling back to clearing memory and re-prefilling from scratch. For SWA-hybrid
models (`llama_model_n_swa > 0`, e.g. LFM3), per-turn checkpoints are skipped to
bound RAM, while a single static system-prompt checkpoint (capped at 8 MB, with
a `sys_ckpt_skip` diagnostic event if exceeded) preserves the system+tool-catalog
prefix across turns even after `<think>` or tool calls. Cancel / trim / unload
always drop the session.

Idle residency and speculative pre-warming:

- Weights stay mapped while “keep loaded” is on (unchanged).
- The text session (`llama_context` + KV/hybrid state) is released on
  `onTrimMemory` critical/complete **before** policy unload, on explicit unload,
  after media/speech turns, and before the Settings benchmark allocates a fresh
  context.
- **Speculative background KV pre-warming** of the static tool system prompt
  after model load is strictly best-effort and abortable: it runs only after a
  brief post-load settle window when the device has comfortable free-RAM
  headroom, no recent memory trim has occurred, and a tool-heavy capability
  (web search or mounted workspace) is active. On tight-RAM devices (such as
  6–8 GB phones after loading a multimodal model), stability takes precedence
  over cold Turn-1 tool TTFT so eager context allocation does not provoke
  `TRIM_MEMORY_RUNNING_CRITICAL`. Note also that if Turn 1 is routed to the
  short fast-chat system prompt (for example, a standalone greeting), the
  diverging prefix clears any pre-warmed tool checkpoint rather than retaining
  it across prompts.
- Background-mode docs are updated to match: idle may hold weights; KV is not a
  guaranteed idle resident.

### 4. Persistent pinned threadpools and prefill thread policy

Amended 2026-11-29 ([#347](https://github.com/NotCherry/LFM3Pocket/pull/347)),
2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365)), and
2026-12-02 ([#374](https://github.com/NotCherry/LFM3Pocket/pull/374)).

Native contexts attach persistent `ggml_threadpool` instances via
`llama_attach_threadpool(...)` instead of spawning/joining a disposable pool on
every token. Both Java (`CpuTopology`) and C++ (`cpu_topology.h`) enumerate the
same real CPU IDs from `/sys/devices/system/cpu/possible` (falling back to
`present`, then configured CPU count — never mixing online vs configured counts
under hotplug) and must remain in exact parity via shared test vectors verified
in CI.

Core classification follows a three-tier hierarchy:

1. **MIDR identification** (`/proc/cpuinfo` per-CPU implementer + part,
   tolerating offline CPU gaps via sibling frequency/capacity hints) to separate
   efficiency/little cores from performance/big/prime cores.
2. **Linux EAS `cpu_capacity`** (`0..1024`, Android 10+), treating cores below
   50% of maximum capacity as little cores.
3. **Frequency-cluster fallback** (`cpuinfo_max_freq`) when neither MIDR nor
   capacity is readable.

Pinning and thread-count invariants:

- **Performance-descending `strict_cpu` masks:** Eligible CPU lists are ordered
  descending by performance (`capacity` → `max_freq` → `cpu_id`), and
  `attach_persistent_threadpools` sets only the top `nth` CPU bits in
  `cpumask` with `strict_cpu = true`. This guarantees that whenever `nth` is
  smaller than the cluster size (for example, 6-thread decode on an 8-core
  Oryon SoC or manual thread overrides), Prime/Big cores are always assigned
  first instead of the lowest CPU indices.
- **Single-token decode and speculative draft verification** always run on the
  pinned decode threadpool. Verification covers the adaptive suffix drafter and
  the optional neural draft model ([ADR 0054](0054-stacked-lossless-speculative-decoding.md)). On
  ≥3-cluster `ALL_BIG` SoCs (such as `1×X925 + 3×X4 + 4×A720`), decode pins to
  the top two clusters (`4` cores); on 2-cluster `ALL_BIG` SoCs (such as
  `2×Oryon-Prime + 6×Oryon-Perf`), decode uses ~80% of cores (`6` on 8-core)
  pinned to the fastest CPUs.
- **Batched prompt prefill** (`n_threads_batch`) when `n_threads >= 2`:
  - On **`MIXED` SoCs with confirmed little cores** (Tier 1 or Tier 2,
    including `2+6` RMX2170, `1+3+4` / `1+4+3` / `1+3+2+2` Snapdragon, and
    `1+2+3+4` Exynos), prefill pins exclusively to the performance cluster(s)
    (`max(decode_threads, fast_cores)`), preventing slow little cores from
    stalling busy-spin `ggml_barrier`s and leaving little cores free for OS/UI.
    This holds even when `cpuinfo_max_freq` is unreadable.
  - On **`ALL_BIG` SoCs** (zero little cores), **`UNIFORM`** SoCs, and Tier 3
    multi-cluster frequency fallbacks, prefill retains the 80% / max-6 headroom
    rule (`min(6, hw * 4 / 5)` for `hw > 4`, pinned to the fastest 6 cores on
    `ALL_BIG`) so 2 cores remain free for Android UI/`system_server`, while
    still honoring explicit higher user thread counts (e.g., 7–8 for A/B
    benchmarking). Tier 3 two-cluster fallbacks with `fast_cores <= 2` retain
    the `fast_cores` cap.
  - An explicit one-thread setting stays one thread for both phases.
- **Multimodal projector (`mtmd`) threads:** `recommended_mm_threads()` uses
  configured `total_cpus` with the same conservative 80% / max-6 headroom rule
  (`min(6, hw * 4 / 5)` for `hw > 4`) so vision/audio encoding leaves UI
  headroom on `ALL_BIG` and `UNIFORM` SoCs alike.

## Consequences

- Phone APKs keep persistent performance-core threadpools. Kernel choice follows
  the CPU variant and KleidiAI path ([ADR 0048](0048-dynamic-arm64-cpu-variants.md),
  [ADR 0049](0049-offline-arm-kleidiai.md)). ~~Unsupported SoCs get a readable error.~~
  A phone without DOTPROD loads the ARMv8.0 baseline ([ADR 0048](0048-dynamic-arm64-cpu-variants.md)).
  Load fails with a readable error only when no CPU backend loads.
- Note on FP16 accumulation: with `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC`, ggml
  uses 8-wide F16 FMA (`fmla v0.8h`) on F16 vector dot products (the same path
  used by upstream llama.cpp / llama.rn `v8_2_dotprod` builds); quantized GEMM
  (`Q4_K`/`Q8_K`) continues to accumulate in `int32`/`fp32`.
- Multi-turn chat skips shared-prefix prefill when hybrid memory or the bounded
  SWA system-prompt checkpoint allows.
- Peak RAM during prefill is lower with `n_ubatch <= 512`, and trim still
  releases the session.
- Decode and speculative draft verification stay off little cores on 2-cluster
  and ≥3-cluster SoCs alike. The measured tok/s table stays in
  [`PERF_ARM64.md`](../PERF_ARM64.md).
