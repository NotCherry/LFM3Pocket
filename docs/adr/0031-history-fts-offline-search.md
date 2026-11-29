# ADR 0031 — Offline FTS index for saved chat history

- Status: Proposed
- Date: 2026-11-29
- Related: [#352](https://github.com/NotCherry/LFM3Pocket/pull/352), [ADR 0003](0003-turn-write-ahead.md), [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md), [`DESIGN.md`](../DESIGN.md) §6.8

## Context

Saved conversations already live in the private Room database ([ADR 0003](0003-turn-write-ahead.md)). Users need to find prior turns without scrolling every transcript. History is on-device only and excluded from backup; search must follow the same trust boundary.

## Decision

- Add an external-content **FTS4** shadow table (`messages_fts`) over `messages.text` and `messages.speechTranscript`, synced by Room triggers on the content table’s hidden `rowid`.
- Use the **`unicode61` tokenizer with `remove_diacritics=1`** (available at minSdk 26) so Polish and other non-ASCII text match case- and accent-insensitively (for example `zazolc` finds `Zażółć`).
- Queries are built in-process: user input is split on punctuation/whitespace into quoted prefix terms; there is **no network**, no remote index, and no Cloud backup path.
- **Deletion:** deleting a conversation cascades messages; FTS rows are removed via sync triggers. After **delete all history**, run FTS **`optimize`** to compact orphaned term lists (see [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md) for the `VACUUM` / `rebuild` caution).
- UI lives in `HistoryActivity` only ([`DESIGN.md`](../DESIGN.md) §6.8); `MainActivity` is unchanged ([ADR 0024](0024-settings-section-controllers.md)).

## Consequences

- History search works fully offline with bounded latency on a worker separate from list open/delete I/O.
- Index size is modest because the FTS table stores no duplicate full text (external content).
- Tokenizer and diacritic rules are fixed at schema v8; changing them later requires a new migration and FTS `rebuild`.

## Alternatives considered

- **`simple` tokenizer.** Rejected. ASCII-only case folding breaks Polish (`łódź` vs `Łódź`).
- **Store only `simple` and fold query text in Kotlin.** Rejected. Duplicates SQLite behavior and drifts from how terms are indexed.
- **Server-side or Android SearchManager index.** Rejected. Violates offline-only history privacy.