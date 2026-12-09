# ADR 0058 — 128k context ceiling and Auto answer room

- Status: Accepted
- Date: 2026-12-09
- Related: [#403](https://github.com/NotCherry/LFM3Pocket/pull/403), [ADR 0034](0034-reasoning-level-and-history.md), [ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [`DESIGN.md`](../DESIGN.md) §6.3, §6.7, and §13

## Context

Settings let the user raise the context window, but the ceiling was 8192 tokens. The lower bound stayed 512 and the step stayed 256. Settings, generation, the speed test, and speech each carried a copied 8192 ceiling rather than one shared range. Models and long transcripts need more than 8k tokens. A larger window also costs KV memory on a phone.

Separately, [ADR 0034](0034-reasoning-level-and-history.md) decision 1 left **Auto** as an open assistant turn with no thinking cap. Auto is the default. Off, Low, Medium, and High already bound or skip the think block, and Low, Medium, and High clamp their nominal budgets (192, 512, and 1536) so the answer keeps room. Auto did not. A thinking model could spend the whole reply limit inside the think block and finish with an empty visible answer.

Auto was already eligible for speculative decoding, because an explicit reasoning budget is what keeps a turn on the sequential decoder ([ADR 0011](0011-ngram-mod-prompt-lookup.md), [ADR 0054](0054-stacked-lossless-speculative-decoding.md)). Drafting could therefore run through an entire think block and hit the reply limit before the answer started.

## Decision

1. **The context ceiling is 131072 tokens (128k).** The lower bound stays 512 and the step stays 256. The default stays **4096**. Settings and the checks on generation, the speed test, and speech share that one range. The prefill batch cap ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)) and the speculative drafter's cross-turn history bound stay as they were. They are independent of this ceiling. A context that cannot be allocated still fails the turn with an insufficient-memory report. If a GPU context cannot be allocated, the model still reloads on CPU and retries. Those recovery paths are unchanged.
2. **Auto keeps room for the visible answer.** Auto still leaves the assistant turn open: the model decides whether to open a think block, and the prompt does not open one. This amends [ADR 0034](0034-reasoning-level-and-history.md) decision 1, which left that open turn uncapped. Once a think block is open, a safety budget closes it before the reply limit runs out, and generation continues into the answer. The budget uses the room still left in the reply, also limited by the context that remains. On a normal reply limit the answer keeps roughly a quarter of that room, and the reserved share never grows past 256 tokens. The default reply limit of 512 therefore keeps 128 tokens for the answer. A reply limit of 1024 or more keeps 256. A shorter remainder keeps a larger fraction of a smaller room, about half when fewer than 64 tokens are left. When fewer than 16 tokens are left, the safety budget does not apply. The same ceiling clamps Low, Medium, and High when the remaining context is tighter than their nominal budget. A think block opened again after the budget is spent is closed at once, so the turn cannot return to an open-ended trace. A reply that never opens a think block is unchanged: the reservation is not taken from it.
3. **Auto may still draft, and hands off when thinking starts.** Prompt lookup stays opt-in and off by default. An Auto turn may use it. If the model opens a think block while drafting, drafting stops and the rest of the turn is sequential, under the safety budget in decision 2, including the same trim-or-reprefill handoff already used when a tool trigger leaves the drafter. Low, Medium, and High still do not speculate: they open the think block in the prompt and carry a positive budget. [ADR 0011](0011-ngram-mod-prompt-lookup.md) and [ADR 0054](0054-stacked-lossless-speculative-decoding.md) stay accurate on that point and are not amended.

## Consequences

- A low-RAM phone can fail to allocate a large context. The failure is the existing insufficient-memory report, or a GPU allocation that reloads on CPU. The default of 4096 does not put that pressure on a first run.
- A thinking model on Auto can no longer consume the entire reply limit inside the trace when the safety budget applies. Room remains for a visible answer. The model can still stop before it fills that room.
- Omni, and any model that never opens a think block, keeps the open Auto turn from [ADR 0034](0034-reasoning-level-and-history.md).
- An explicit level still uses 192, 512, or 1536 when the remaining room allows, and shrinks to the safety cap when the window is tight.
- An Auto turn that starts thinking during drafting pays the handoff, which on hybrid memory may re-prefill, and then decodes sequentially.
- The reply limit itself is unchanged: 1–2048 tokens, and still shorter than the context window.

## Alternatives considered

- **Keep the 8192 ceiling.** Rejected. Long transcripts need a higher ceiling, and the default stays 4096 so existing phones do not allocate 128k unless the user asks.
- **Leave Auto unbounded.** Rejected. Thinking models finished with an empty visible answer.
- **Turn speculation off for every Auto turn.** Rejected. Most Auto turns never open a think block. Drafting those turns stays the fast path. The handoff runs only after a think block opens.
- **Reserve answer room even when the model does not think.** Rejected. That would shorten ordinary replies. The reservation applies to the think phase.
