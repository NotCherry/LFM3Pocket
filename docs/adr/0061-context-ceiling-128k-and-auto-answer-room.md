# ADR 0061 — 128k context ceiling and Auto answer room

- Status: Accepted
- Date: 2026-12-09
- Related: [#403](https://github.com/NotCherry/LFM3Pocket/pull/403), [ADR 0034](0034-reasoning-level-and-history.md), [ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [`DESIGN.md`](../DESIGN.md) §6.3, §6.7, and §13

## Context

Settings let the user raise the context window, but the ceiling was 8192 tokens. The lower bound stayed 512 and the step stayed 256. Settings, generation, the speed test, and speech each carried a copied 8192 ceiling rather than one shared range. Models and long transcripts need more than 8k tokens. A larger window also costs KV memory on a phone.

Separately, [ADR 0034](0034-reasoning-level-and-history.md) decision 1 left **Auto** as an open assistant turn with no thinking cap. Auto is the default. Off, Low, Medium, and High already bound or skip the think block, and Low, Medium, and High clamp their nominal budgets (192, 512, and 1536) so the answer keeps room. Auto did not. A thinking model could spend the whole reply limit inside the think block and finish with an empty visible answer.

Auto was already eligible for speculative decoding, because an explicit reasoning budget is what keeps a turn on the sequential decoder ([ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md)). Drafting could therefore run through an entire think block and hit the reply limit before the answer started.

## Decision

1. **The context ceiling is 131072 tokens (128k).** The lower bound stays 512 and the step stays 256. The default stays **4096**. Settings and the checks on generation, the speed test, and speech share that one range. The prefill batch cap ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)) and the speculative drafter's cross-turn history bound stay as they were. They are independent of this ceiling. A context that cannot be allocated still fails the turn with an insufficient-memory report. If a GPU context cannot be allocated, the model still reloads on CPU and retries. Those recovery paths are unchanged.
2. **Auto keeps room for the visible answer.** Auto still leaves the assistant turn open: the model decides whether to open a think block, and the prompt does not open one. This amends [ADR 0034](0034-reasoning-level-and-history.md) decision 1, which left that open turn uncapped, and decision 3, whose settings clamp is no longer the last word on Low, Medium, and High. Once a think block is open, a safety budget closes it before the reply limit runs out, and generation continues into the answer. The budget uses the room still left in the reply: the reply limit at the start of that phase, or less when the context is nearly full. When at least 64 tokens remain, the answer reservation is one quarter of that room, at least 96 tokens and at most 256, and thinking receives the rest with a floor of 32 tokens. From 64 through 127 tokens that floor binds, so the answer keeps room minus 32 rather than the full 96. From 128 through 383 the reservation is a flat 96. Below 64 tokens the split is half. Below 16 tokens there is no thinking budget. At the default reply limit of 512 the answer keeps 128 tokens. At 1024 or more it keeps 256. A reply limit of 256 keeps 96. The same reservation caps an explicit level: the turn uses the smaller of the settings clamp and this safety cap, including at an ordinary reply limit. High with 512 tokens of room is 410 in settings and 384 after the safety cap. High at 1024 is 820, then 768. Low at 256 is 192, then 160. When the reply limit is under 64 tokens, settings request the Auto sentinel for Low, Medium, and High as well, so the settings clamp is skipped, the safety budget applies, and those turns may draft. The prompt still opens the think block. A think block opened again after the budget is spent is closed at once, so the turn cannot return to an open-ended trace. A reply that never opens a think block is unchanged: the reservation is not taken from it.
3. **Auto may still draft, and hands off when thinking starts.** Prompt lookup stays opt-in and off by default. An Auto turn may use it. If the model opens a think block while drafting, drafting stops and the rest of the turn is sequential, under the safety budget in decision 2, including the same trim-or-reprefill handoff already used when a tool trigger leaves the drafter. Low, Medium, and High do not speculate while they carry a positive budget: they open the think block in the prompt. A reply limit under 64 tokens is the exception in decision 2. [ADR 0011](0011-ngram-mod-prompt-lookup.md) and [ADR 0054](0054-stacked-lossless-speculative-decoding.md) stay accurate for a positive budget and are not amended.

## Consequences

- A low-RAM phone can fail to allocate a large context. The failure is the existing insufficient-memory report, or a GPU allocation that reloads on CPU. The default of 4096 does not put that pressure on a first run.
- A thinking model on Auto can no longer consume the entire reply limit inside the trace when the safety budget applies. Room remains for a visible answer. The model can still stop before it fills that room.
- Omni, and any model that never opens a think block, keeps the open Auto turn from [ADR 0034](0034-reasoning-level-and-history.md).
- An explicit level uses the smaller of its settings clamp (nominal 192, 512, or 1536, already reduced so the answer keeps room) and the safety cap. That cap can be the smaller one at an ordinary reply limit. High at the default reply limit of 512 thinks for 384 tokens, not the 410 the settings clamp alone would allow.
- An Auto turn that starts thinking during drafting pays the handoff, which on hybrid memory may re-prefill, and then decodes sequentially.
- The reply limit itself is unchanged: 1–2048 tokens, and still shorter than the context window.

## Alternatives considered

- **Keep the 8192 ceiling.** Rejected. Long transcripts need a higher ceiling, and the default stays 4096 so existing phones do not allocate 128k unless the user asks.
- **Leave Auto unbounded.** Rejected. Thinking models finished with an empty visible answer.
- **Turn speculation off for every Auto turn.** Rejected. Most Auto turns never open a think block. Drafting those turns stays the fast path. The handoff runs only after a think block opens.
- **Reserve answer room even when the model does not think.** Rejected. That would shorten ordinary replies. The reservation applies to the think phase.
