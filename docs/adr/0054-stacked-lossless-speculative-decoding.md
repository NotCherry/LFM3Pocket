# ADR 0054 — Stacked Lossless Speculative Decoding (Adaptive Suffix + Opt-In Neural Drafter)

- Status: Accepted
- Date: 2026-12-06
- Related: [#387](https://github.com/NotCherry/LFM3Pocket/pull/387), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0048](0048-dynamic-arm64-cpu-variants.md), [`PERF_ARM64.md`](../PERF_ARM64.md)

## Context

[ADR 0011](0011-ngram-mod-prompt-lookup.md) introduced `COMMON_SPECULATIVE_TYPE_NGRAM_MOD` (compiling `common/ngram-mod.cpp` from llama.cpp with fixed `n_match = 16`, `n_max = 12`). Real-device profiling on POCO X8 Pro Max (`Dimensity 9500s`, `arm64-v8.6_1` + KleidiAI) exposed two limitations:

1. **Rigid `n = 16` matching under-triggers on real phone workloads:** Structured replies, multi-turn Q&A over PDFs/workspace notes, code edits, and repeated tool JSON frequently share 3–12 token suffixes that `n = 16` misses, while `common/ngram-mod.cpp` is an internal llama.cpp `common/` source file that drifts across toolchain upgrades.
2. **No path for modern parallel neural drafters (DSpark / DFlash) on high-RAM flagships:** Modern 12–16 GB Android flagships (or GPU-offloaded workloads where target decode is memory-bandwidth-bound) can optionally host a lightweight same-vocab draft GGUF (such as Liquid AI / DeepSeek DSpark, DFlash, or a small draft model) while 4–6 GB phones must keep draft models strictly opt-in (preserving [ADR 0011](0011-ngram-mod-prompt-lookup.md)'s zero-extra-download baseline).

Separately, profiling revealed a severe CPU prefill regression (~11.5× slowdown in `v0.28.0`/`v0.29.0`): passing `GGML_BACKEND_DEVICE_TYPE_CPU` into `llama_model_params.devices` created a duplicate CPU backend that bypassed `llama_attach_threadpool` and ran single-core disposable pools.

## Decision

1. **Fix CPU-only device selection (`--device none` idiom):**
   - `cpu_only_device_list()` returns `{ nullptr }` so `llama_context` uses its own threadpool-attached `backend_cpu`, and `attach_persistent_threadpools` saves/restores the caller's exact `sched_getaffinity` CPU mask on detach. Speculative verification stays on the pinned decode threadpool ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md) §4).
2. **Replace `common/ngram-mod.cpp` with standalone `AdaptiveSuffixDrafter` (amends [ADR 0011](0011-ngram-mod-prompt-lookup.md) §1 & §3):**
   - Remove the direct `common/ngram-mod.cpp` build dependency from `CMakeLists.txt`.
   - Use a self-contained 4-tier suffix matcher (`n = 12, 6, 4, 3`, 65,536 slots per tier ≈ **2 MB RAM**, reused across turns inside `ModelHandle`, zero extra model weights) with online O(1) per-token indexing, conversation-scoped cross-turn history (cleared on conversation switch), and aggressive exponential backoff cooldown on short tiers (`n <= 4`) so unpredictable novel prose avoids verification drag.
   - Keep `Settings → Lossless speculative decode` **OFF by default** (opt-in, identical to ADR 0011 §2). Every drafted token is strictly verified by the target model's sampler chain (mathematically lossless).
3. **Add strictly opt-in `NeuralDrafter` (`DSpark` / `DFlash` / `Draft-Simple` GGUF) stacked behind `AdaptiveSuffixDrafter`:**
   - Users on higher-RAM devices may optionally import a compatible draft GGUF in Settings. Compatibility (vocab, architecture/variant, and `target_layers` metadata) is validated **before** persisting or replacing an existing draft.
   - **Vocab safety:** Drafted tokens are strictly filtered against `[0, n_vocab_tgt)` before verification so a draft with minor special-token padding can never trigger a `llama_process` error.
   - **Zero overhead outside speculative turns:** Draft hidden-state injection (`on_target_decoded`) runs **only** on turns eligible for speculative decoding (never on reasoning-budget turns, multimodal turns, non-literal grammar turns, or when speculation is OFF).
   - **Cost-aware circuit breaker:** When average accepted tokens per neural draft call drops below `1.4` over a rolling window, the neural drafter backs off for the remainder of the turn while `AdaptiveSuffixDrafter` continues.
   - **RAM budget:** Unlike the ~2 MB suffix tables, an opt-in neural drafter loads a second GGUF plus a second KV context matching `n_ctx` (typically ~150–400 MB extra RSS depending on draft quantization and context length). Therefore it stays strictly opt-in and is **not** recommended on 4 GB phones (matching ADR 0011's original memory constraint).

## Consequences

- **Measured POCO X8 Pro Max (`Dimensity 9500s`) tradeoffs ([`PERF_ARM64.md`](../PERF_ARM64.md)):**
  - `LFM3-1.7B-QAD-Q4_0` CPU: sequential `29.09 tok/s` → `AdaptiveSuffixDrafter` **`40.11 tok/s` (`1.38×`, 71.4% accept)** vs `DSpark + Suffix` **`39.63 tok/s` (`1.36×`, 75.3% accept)**. On a fast 1.7B KleidiAI CPU target, the ~2 MB zero-download Adaptive Suffix already matches or slightly beats DSpark because target verification is already fast; neural drafting primarily pays off on heavier/bandwidth-bound targets (e.g. Vulkan `Q4_0`: `3.17 → 3.96 tok/s`, `1.25×`, or larger 3B–8B models).
  - Unpredictable novel prose can dip slightly below sequential (`~0.95×` before tightened short-tier backoff) when short tiers miss; tightened `n <= 4` cooldown limits worst-case drag.
- Zero reliance on upstream `llama.cpp/common/ngram-mod.cpp` internals across future llama.cpp bumps.
- Benchmarks explicitly distinguish target-only `pp` vs `pp (+draft)` when a neural draft model is attached.

## Alternatives considered

- **Keep `common/ngram-mod.cpp` alongside `NeuralDrafter`:** Rejected. Rigid `n = 16` missed most real-chat suffix hits and coupled Hanami to private `llama-common` source files.
- **Enable neural draft models by default or bundle a draft GGUF in the APK:** Rejected. Violates Hanami's zero-bundled-weights policy and 4–6 GB phone RAM targets.
