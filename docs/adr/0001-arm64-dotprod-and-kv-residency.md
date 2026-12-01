# ADR 0001 — arm64 DOTPROD kernels and text KV residency

- Status: Accepted
- Date: 2026-11-16
- PR: #172
- Amended: 2026-11-29 ([#347](https://github.com/NotCherry/LFM3Pocket/pull/347) decoupled `n_threads_batch` for prompt prefill while keeping single-token decode and `ngram-mod` draft verification on decode threads)
- Amended: 2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365) raised phone `arm64-v8a` ISA to `armv8.2-a+fp16+dotprod` with `asimdhp` runtime gate; attached persistent big-core `ggml_threadpool`s; capped `n_batch`/`n_ubatch` at `512`; added single bounded SWA system-prompt KV checkpoint; refined 2-cluster prefill cap to `fast_cores <= 2`)
- Amended: 2026-12-01 ([#370](https://github.com/NotCherry/LFM3Pocket/pull/370), [#372](https://github.com/NotCherry/LFM3Pocket/pull/372): gated speculative background KV pre-warming behind memory headroom, trim cooldown, and active tool-mode likelihood; prioritized memory stability over cold Turn-1 TTFT on tight-RAM devices)
- Related: [ADR 0045](0045-background-system-prompt-kv-prewarm.md) ([#368](https://github.com/NotCherry/LFM3Pocket/pull/368) background system-prompt KV pre-warm after model load)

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

| Flag | Value | Why |
| --- | --- | --- |
| `GGML_NATIVE` | `OFF` | Required for cross-compile / F-Droid |
| `GGML_CPU_ARM_ARCH` | `armv8.2-a+fp16+dotprod` | Enables both DOTPROD (`sdot`) and 8-wide vector FP16 (`fmla v0.8h`, `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC`) on ARMv8.2-A SoCs; matches llama.rn `v8_2_dotprod` + FP16 vector kernels |
| `+i8mm` | **Omitted** | Snapdragon 720G (RMX2170) has DOTPROD + FP16 (`asimddp` + `asimdhp`), not i8mm |
| `GGML_OPENMP` | `OFF` | llama.cpp Android NDK limitation |
| `GGML_CPU_KLEIDIAI` | `OFF` | FetchContent breaks offline / reproducible builds |
| Debug/Release `-O3` | Via `add_compile_options` on Debug, Release, and RelWithDebInfo (not `CACHE FORCE`) | Applies to ggml-cpu as well as JNI; keep NDK flags and asserts (`-DNDEBUG` not forced in Debug) |
| `n_batch` / `n_ubatch` | `<= 512` (`kMaxUbatchTokens`) | Keeps prefill activation scratch in mobile L2/L3 cache and curbs prefill RSS spikes (`trim=5/10`) |

### 2. Devices without DOTPROD or vector FP16 (`asimdhp`)

Amended 2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365)).

The phone flavor **requires** both DOTPROD (`asimddp`) and ARMv8.2-A vector FP16
arithmetic (`asimdhp`, Cortex-A75/A76 / Snapdragon 845-class and newer; every
ARMv8.2-A+DOTPROD SoC ships `asimdhp` alongside `asimddp`). Older cores
(A53/A57/A72/A73) or devices exposing only scalar `fphp` without `asimdhp` would
hit `SIGILL` inside ggml vector kernels.

They still **use the app** without crashing:

1. Java checks `/proc/cpuinfo` `Features` lines by exact whole-token match for
   both `asimddp`/`dotprod` (`CpuTopology.hasDotProd`) and `asimdhp`
   (`CpuTopology.hasFp16`, intentionally excluding scalar-only `fphp`) before
   calling into decode-heavy JNI (`NativeInferenceEngine.loadModel`).
2. If either feature is missing, load fails with a clear English message instead
   of starting inference.
3. x86_64 `smoke` / emulator builds do not set `GGML_CPU_ARM_ARCH`, so CI is
   unaffected.
4. A future PocketPal-style multi-`.so` ladder can widen support without changing
   this ADR’s baseline.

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

Amended 2026-11-29 ([#347](https://github.com/NotCherry/LFM3Pocket/pull/347)) and
2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365)).

Native contexts attach persistent `ggml_threadpool` instances via
`llama_attach_threadpool(...)` instead of spawning/joining a disposable pool on
every token. Whenever a pool's thread count fits inside the detected fast cluster
(`big` on 2-cluster SoCs, `big+mid` on ≥3-cluster SoCs), its `cpumask` and
`strict_cpu` pin workers exclusively to those cores so Android EAS cannot place
decode or `ngram-mod` verification workers on slow little cores behind busy-spin
`ggml_barrier`s.

- **Single-token decode and `ngram-mod` draft verification** always run on the
  pinned decode threadpool (`ScopedVerifyThreadpool` temporarily binds
  `threadpool_batch = decode_pool` during `ngram-mod` verification so 3-cluster
  and 4+4 SoCs with a wider unpinned prefill pool still keep little cores idle
  during verification).
- **Batched prompt prefill** (`n_threads_batch`) when `n_threads >= 2`:
  - On **2-cluster SoCs with ≤ 2 big cores** (e.g. RMX2170 `2×A76 + 6×A55`, where
    a 3:1 little:big ratio stalls `ggml_barrier`s in prefill static ops), prefill
    defaults to the big cluster (`max(decode_threads, fast_cores)`), while still
    honoring higher explicit user thread counts.
  - On **4+4 two-cluster**, **≥3-cluster**, and **homogeneous/unknown** SoCs,
    prefill retains `#347`'s wider pool: every logical core if ≤ 4 cores,
    otherwise about 80% of logical cores capped at 6 (never below decode threads).
  - An explicit one-thread setting stays one thread for both phases.

## Consequences

- Phone APKs are faster on supported SoCs (both DOTPROD GEMM and vector FP16
  attention/KV ops, with persistent big-core threadpools); unsupported SoCs get
  a readable error.
- Note on FP16 accumulation: with `__ARM_FEATURE_FP16_VECTOR_ARITHMETIC`, ggml
  uses 8-wide F16 FMA (`fmla v0.8h`) on F16 vector dot products (the same path
  used by upstream llama.cpp / llama.rn `v8_2_dotprod` builds); quantized GEMM
  (`Q4_K`/`Q8_K`) continues to accumulate in `int32`/`fp32`.
- Multi-turn chat skips shared-prefix prefill when hybrid memory or the bounded
  SWA system-prompt checkpoint allows.
- Peak RAM during prefill is lower with `n_ubatch <= 512`, and trim still
  releases the session.
- Decode and `ngram-mod` draft verification stay off little cores on 2-cluster
  and ≥3-cluster SoCs alike. The measured tok/s table stays in
  [`PERF_ARM64.md`](../PERF_ARM64.md).
