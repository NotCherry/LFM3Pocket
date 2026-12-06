# ADR 0011 — ngram-mod prompt lookup (speculative decode without a draft model)

- Status: Accepted
- Date: 2026-11-17
- Amended: 2026-11-23 ([#212](https://github.com/NotCherry/LFM3Pocket/pull/212) hybrid fallback)
- Amended: 2026-11-24 ([#305](https://github.com/NotCherry/LFM3Pocket/issues/305) compile only `common/ngram-mod.cpp` directly with `LLAMA_BUILD_COMMON=OFF` instead of linking the full `llama-common` library)
- Amended: 2026-12-01 ([#365](https://github.com/NotCherry/LFM3Pocket/pull/365) keep `ngram-mod` active during prose when a deferred literal tool-grammar trigger like `<tool_call>` is configured, handing off cleanly to the GBNF grammar sampler on trigger match)
- Amended: 2026-12-06 ([#387](https://github.com/NotCherry/LFM3Pocket/pull/387) / [ADR 0054](0054-stacked-lossless-speculative-decoding.md): §1 and §3 replaced `common/ngram-mod.cpp` with standalone 4-tier `AdaptiveSuffixDrafter` (~2 MB reusable tables) and added strictly opt-in `NeuralDrafter` (DSpark / DFlash / Draft-Simple GGUF) for high-RAM devices while preserving default-OFF and 4 GB RAM safety)

## Context

Hanami targets mid/low-end arm64 phones with a single LFM2/LFM3 GGUF (hundreds of MB–few GB RAM).
Owner goal: faster decode without another large download.

llama.cpp v0.8.0 (`8642541b255bfb5dc39cd351a178be09013a55d6`) supports several speculative paths in
`common/speculative.cpp`:

| Approach | Extra download | RAM | On-device fit |
| --- | --- | --- | --- |
| Draft model (simple / MTP / Eagle / DFlash) | Second GGUF, vocab must match | ~doubles weights + second context | Poor on 4 GB phones |
| `ngram-cache` | Optional static corpus file | Cache files | Skipped (no bundled corpus) |
| `ngram-simple` | None | Small | Moderate; mostly prompt-local repeats |
| **`ngram-mod`** | **None** | ~4 MB open-address table | **Best fit when enabled** |

`ngram-mod` drafts up to *M* tokens from an in-memory n-gram map built from the live prompt and accepted
generation; the **target** model verifies drafts in one batched `llama_process` (same acceptance rules as
`common_sampler_sample_and_accept_n`). Output distribution matches sequential sampling when verification
succeeds (llama.cpp guarantees for this path).

LFM hybrid memory may not support partial sequence removal. Hanami already clears and re-prefills chat KV when a partial trim fails ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)).
Prompt lookup needs one further trim, of the last prompt token, before it can draft. If that trim fails, the turn does not fail and does not stay on the speculative path: it decodes sequentially ([#212](https://github.com/NotCherry/LFM3Pocket/pull/212)).
When prompt lookup does run on a context that can remove only a whole sequence, rejected drafts roll back with llama.cpp sequence checkpoints (same as `examples/speculative-simple`).

## Decision

1. Compile `common/ngram-mod.cpp` directly (no `llama-common` static link) and enable **`COMMON_SPECULATIVE_TYPE_NGRAM_MOD`**
   behind **Settings → Prompt lookup decode (ngram-mod)** (`settings_prompt_lookup`), persisted in the
   inference DataStore key `prompt_lookup`.
2. **Default: OFF** until measured on a physical arm64 device (bounded ~4 MB table, no extra GGUF).
   Users opt in via Settings; multimodal turns and strict reasoning-budget turns keep the sequential decoder regardless.
3. Phone-tuned params (smaller than llama-cli defaults tuned for server GPUs):
   - `n_match = 16`, `n_min = 2`, `n_max = 12` (`kNgramMaxDraft = 12`).
4. Settings **Run speed test** (`settings_bench_run`) reports **sequential** and **ngram-mod** tg tok/s
   plus draft acceptance % on the loaded model (emulator x86_64 is not representative of arm64 DOTPROD).
5. **Hybrid fallback.** If the loaded context cannot trim the prompt tail that prompt lookup needs,
   that turn uses the sequential decoder. The user still gets a reply. Checkpoints are the rollback
   method only for a prompt-lookup turn that actually starts.
6. **Deferred literal tool-grammar handoff (Amended 2026-12-01, #365).** When Web Search or Android
   tools are active, `native.cpp` extracts the literal grammar trigger (e.g. `<tool_call>`). Rather
   than skipping `ngram-mod` for the entire turn (`spec_skip`), `generate_ngram_mod` stays active
   for prose generation while watching emitted pieces for the literal trigger. As soon as the trigger
   is emitted, `generate_ngram_mod` stops at that exact token, prepares KV/logits (or signals
   `handoff_needs_reprefill` to clear and re-prefill `prompt + generated` if hybrid memory rejects
   partial trimming at `eval_pos`), replays the tail through the lazy GBNF grammar sampler (reporting
   `spec_handoff_fail` if replay throws), and continues sequentially under the grammar. On hybrid
   models, keeping `ngram-mod` active on tool/Web Search turns allocates `n_rs_seq = kNgramMaxDraft`
   recurrent rollback slots in `llama_context_params` (bounded to the 12-token draft cap).

Draft-model speculative decoding remains **out of scope** until users can opt into a second small GGUF
without blowing the 4 GB budget.

## Consequences

- Best speedups when assistant output reuses prompt/history n-grams (templated answers, lists, code
  scaffolding, and prose quoting Web Search snippets). Creative paraphrase may see little gain —
  acceptance rate drops, overhead is small.
- Hybrid LFM contexts that cannot trim the prompt tail skip prompt lookup for that turn and decode
  sequentially; if partial trimming fails mid-turn at a `<tool_call>` handoff, Hanami recovers via
  clean re-prefill (`spec_handoff_reprefill`) without losing already-streamed tokens.
- Enabling `ngram-mod` on Web Search / tool turns increases hybrid recurrent rollback RAM by
  `kNgramMaxDraft` (12) slots while prompt lookup is opted in.
- Measurement on physical arm64 (e.g. RMX2170 + LFM3 Q4_K_M) is still required for honest before/after
  numbers; CI smoke only proves the JNI path runs.

## References

- [`PERF_ARM64.md`](../PERF_ARM64.md) — benchmark fields
- [`UI_E2E_CONTRACT.md`](../UI_E2E_CONTRACT.md) — `settings_prompt_lookup`, `settings_bench_*`
- llama.cpp: `common/speculative.cpp`, `examples/speculative-simple/speculative-simple.cpp`