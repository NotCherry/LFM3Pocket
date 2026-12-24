# ADR 0074 — Liquid AI LFM3 Drafters (`DFlash2` & `DSpark`) and One-Tap Drafter Download

- Status: Accepted
- Date: 2026-12-24
- Related: [#618](https://github.com/NotCherry/LFM3Pocket/pull/618), [ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0045](0045-background-system-prompt-kv-prewarm.md), [ADR 0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md), [ADR 0070](0070-kotlin-first.md)

## Context

Liquid AI published the official [`LiquidAI/lfm3-drafters`](https://huggingface.co/collections/LiquidAI/lfm3-drafters) collection (2026-12-21) containing GGUF speculative-decoding drafters for both `LFM3-1.7B` and `LFM3-VL-2B` in two architectures:

- **DFlash2** (`block_size = 16`, `max_draft = 15`, 338.8M params, ~206 MB at `Q4_K_M`, 4.12 accepted tokens/draft in `llama.cpp` single-path mode)
- **DSpark** (`block_size = 9`, `max_draft = 9`, 327.7M params, ~193 MB at `Q4_0`, lighter alternative for compute-constrained devices)

[ADR 0054](0054-stacked-lossless-speculative-decoding.md) previously introduced `NeuralDrafter` for `DSpark`, `DFlash`, and `Draft-Simple`, but:

1. `NeuralDrafter::validate_draft_model()` explicitly rejected `LLAMA_DFLASH_VARIANT_DFLASH2`.
2. Hanami's pinned `llama.cpp` (`b12927`, 2026-12-02) pre-dated upstream DFlash2/NextN/erf-GELU/target-device-gather fixes (`#34254`, `#34431`, `#33695`, `#34462`, `#35642`).
3. `kNgramMaxDraft = 12` capped hybrid LFM3 `n_rs_seq` rollback slots below DFlash2's 15-token block, and `DSpark` was hardcoded to `max_draft = 4`.
4. `prewarmPrefixUtf8` and non-speculative turns (reasoning/media) left `ctx_dft` KV empty while target KV reused `shared > 0`, silently degrading draft acceptance on subsequent turns.
5. Users had no one-tap download flow for official Liquid AI drafters (manual SAF GGUF import only).

## Decision

1. **Upgrade pinned `llama.cpp` to `b13683` (`d5805a310531ead22814f7be4c148252bb0bcb4b`):**
   - Brings in `llama_model_n_embd_nextn()`, DFlash optional attention biases, erf GELU for DSpark/DFlash, DFlash2 fixes, and target-device DFlash feature gathering while keeping NDK r29 (`29.0.14206865`) and KleidiAI `v1.32.0` compatibility.
2. **Add `NeuralDraftKind::DFLASH2` + dynamic `n_rs_seq` + `DSpark` block-9:**
   - Implement DFlash2 selector-lattice decoding in `NeuralDrafter::draft_dflash2()` (no backend sampler chain, `llama_set_embeddings_nextn(ctx_dft, true, false)`, softmax `p_min` pruning on CPU, `0.0` on GPU).
   - Scale `n_rs_seq` dynamically via `NeuralDrafter::recommended_rs_seq()` (15 for DFlash2 `block_size=16`, 12 otherwise) so non-drafter users pay zero extra hybrid rollback RAM.
   - Allow `DSpark` up to `max_draft = 9` (matching official `LFM3-1.7B-DSpark-GGUF` while retaining `0.50` confidence-head pruning).
3. **Eliminate draft KV desync:**
   - Track `synced_kv_pos_` in `NeuralDrafter`.
   - Feed target hidden states into `neural_drafter` during `prewarmPrefixUtf8` when `promptLookup` is enabled.
   - Guard against partial-prefix desync in `run_generate_utf8`: re-prefill cleanly from `0` when `shared < 256`, or fall back to `AdaptiveSuffixDrafter` with `spec_draft_desync` progress telemetry when `shared >= 256` (remaining suffix-only until the conversation resets or target KV trims back to `synced_kv_pos_`).
4. **Curated Kotlin-first one-tap LFM3 drafter download (ADR 0022 + ADR 0070):**
   - Add `ModelDownloadKind.DRAFT_MODEL` backed by `DraftModelManifest.kt`, `DraftModelStore.kt`, and `DraftModelDownloadTask.kt` reusing `ResumablePackDownloader` (HTTP Range resume + streaming SHA-256) and `StateFlow`.
   - Pin 4 compact mobile presets (`LFM3-1.7B` & `LFM3-VL-2B` × `DFlash2 Q4_K_M` / `DSpark Q4_0`) with immutable Hugging Face commit revisions and SHA-256 verification.
   - Recommend the preset matching the loaded target model, show a `< 6 GiB` RAM advisory on constrained phones, auto-enable `promptLookup` on verified completion, attach the drafter immediately (even if completed in the background), and clean up replaced/cleared managed draft files under `filesDir/models/drafts`.

## Consequences

- **Honest mobile speedup expectations:** Liquid AI's headline 4×–4.5× speedups use Liquid's proprietary tree-verification runtime. Upstream `llama.cpp` verifies a single path per draft pass; largest mobile gains appear on GPU backends (Vulkan/OpenCL), higher-precision targets (`Q8_0`/`F16`), and `LFM3-VL-2B` text turns.
- **Zero default RAM/APK impact:** Drafters remain strictly opt-in, never bundled in the APK, and `MainActivity.java` stays untouched under its thin-host ceiling.
- **Deferred follow-up:** Multimodal image-turn speculation (`has_media`) and reasoning-budget speculation (`reasoning_budget > 0`) remain sequential for now and will be evaluated in a follow-up phase.

## Alternatives considered

- **Bundle a drafter GGUF in the APK:** Rejected (violates zero-bundled-weights policy and 4–6 GB phone RAM targets).
- **Keep `b12927` without bumping `llama.cpp`:** Rejected (misses `llama_model_n_embd_nextn`, erf GELU, optional attention biases, and target-device feature gathering needed for official LFM3 DFlash2 checkpoints).
