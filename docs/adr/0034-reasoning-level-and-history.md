# ADR 0034 — Reasoning level, native thinking budget, and history

- Status: Accepted (reconstructed retrospectively); amended by [ADR 0061](0061-context-ceiling-128k-and-auto-answer-room.md)
- Date: 2026-11-26
- Amended: 2026-12-09 ([#403](https://github.com/NotCherry/LFM3Pocket/pull/403), [ADR 0061](0061-context-ceiling-128k-and-auto-answer-room.md): decisions 1 and 3 — Auto still leaves the assistant turn open, and both Auto and the explicit caps keep room for the visible answer under one reservation)
- Related: [#341](https://github.com/NotCherry/LFM3Pocket/pull/341), [`DESIGN.md`](../DESIGN.md) §6.3 and §9, [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md)

## Context

Some Liquid AI text and vision models emit a `<think>…</think>` trace before the answer. LFM3-Omni does not. The reasoning rail ([`DESIGN.md`](../DESIGN.md) §6.3) already keeps that trace out of the answer body, but the app had no user control over whether thinking ran, how long it could run, or whether a reopened conversation still showed it.

Leaving the budget entirely to the model makes thinking-capable models verbose on a phone. Forcing a think block on every model would change Omni replies and existing transcripts.

## Decision

1. **One install-wide level** in Settings → Inference. The choices are Auto, Off, Low, Medium, and High. **Auto is the default** and leaves the assistant turn open, which is the prompt Omni and earlier builds already used.
2. **Off** asks the model to skip thinking and answer directly, by closing an empty think block before generation.
3. **Low, Medium, and High** open a think block and cap native thinking tokens. The accepted nominal budgets are 192, 512, and 1536. Each cap is clamped below the reply limit so the answer still has room. When the cap is reached, generation closes the think block and continues into the answer.
4. **The answer body stays clean.** The trace is extracted for the reasoning rail, including when the think block was opened by the prompt rather than by the model ([`DESIGN.md`](../DESIGN.md) §9). It is not concatenated into the visible answer or the flat end-to-end transcript.
5. **The trace is part of the saved turn.** Schema migration 6→7 stores the cleaned reasoning on the message. History uses the same rail as live chat. A missing trace stays empty; older messages are not rewritten.

## Consequences

- Users can spend more thinking on a hard turn, or turn it off, without a separate model download.
- Omni and any model that ignores the think block keep the Auto behavior.
- A short reply limit can shrink the effective budget. The nominal numbers are ceilings, not a guarantee of that many thinking tokens.
- History grows by the trace text. The trace is on-device only, with the rest of the transcript, and is not a memory the app sends anywhere.

## Alternatives considered

- **Always on, or always off.** Rejected. Omni must stay unchanged, and thinking-capable models need a user cap.
- **A per-conversation level.** Rejected for this decision. The control sits with the other inference limits. The saved trace is still per message, so History shows what that turn actually produced.
- **Keep reasoning only in memory.** Rejected. Reopening a conversation would drop the rail and make History disagree with the live chat.
