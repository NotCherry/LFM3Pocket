# ADR 0031 — Offline FTS index for saved chat history

- Status: Accepted
- Date: 2026-11-29
- Related: [#352](https://github.com/NotCherry/LFM3Pocket/pull/352), [#356](https://github.com/NotCherry/LFM3Pocket/pull/356), [ADR 0003](0003-turn-write-ahead.md), [ADR 0043](0043-release-parity-static-gates.md), [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md), [`DESIGN.md`](../DESIGN.md) §6.8
- Amended: 2026-11-30 ([#356](https://github.com/NotCherry/LFM3Pocket/pull/356) — bounded `l`→`ł` query fallback; `unicode61` `remove_diacritics` does not fold the Polish stroke letter)

## Context

Saved conversations already live in the private Room database ([ADR 0003](0003-turn-write-ahead.md)). Users need to find prior turns without scrolling every transcript. History is on-device only and excluded from backup; search must follow the same trust boundary.

## Decision

- Add an external-content **FTS4** shadow table (`messages_fts`) over `messages.text` and `messages.speechTranscript`, synced by Room triggers on the content table’s hidden `rowid`.
- Use the **`unicode61` tokenizer with `remove_diacritics=1`** (available at minSdk 26). It folds case and combining diacritics (`ą`, `ć`, `ę`, `ń`, `ó`, `ś`, `ź`, `ż`). Polish **ł / Ł** is a stroke letter and has no Unicode decomposition, so the tokenizer leaves it in the index. An ASCII query such as `zazolc` or `lodz` does not match `Zażółć` or `Łódź` through the tokenizer alone.
- A query term with one or two ASCII `l` / `L` letters is expanded into the substitutions of `ł` / `Ł` at those positions: at most four spellings, including the term unchanged. A term with three or more such letters stays unchanged, and the other terms in the same query still expand. The query keeps at most eight of those combinations; further combinations are dropped, and the fallback still runs on the ones that remain. The primary match expression is not repeated. The fallback is not limited to a pure ASCII query: `Łódź lot` expands the `l` in `lot`. Fallback hits are merged with the primary hits and duplicates are dropped. Primary hits are all kept; fallback hits are added until the combined set reaches 100. Order stays by how recently the conversation changed. Search stays on-device ([#356](https://github.com/NotCherry/LFM3Pocket/pull/356)).
- Queries are built in-process: user input is split on punctuation/whitespace into quoted prefix terms; there is **no network**, no remote index, and no Cloud backup path.
- **Deletion:** deleting a conversation cascades messages; FTS rows are removed via sync triggers. After **delete all history**, run FTS **`optimize`** to compact orphaned term lists (see [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md) for the `VACUUM` / `rebuild` caution).
- UI lives in `HistoryActivity` only ([`DESIGN.md`](../DESIGN.md) §6.8); `MainActivity` is unchanged ([ADR 0024](0024-settings-section-controllers.md)).

## Consequences

- History search works fully offline with bounded latency on a worker separate from list open/delete I/O.
- Index size is modest because the FTS table stores no duplicate full text (external content).
- Tokenizer and diacritic rules are fixed at schema v8; changing them later requires a new migration and FTS `rebuild`. That migration joins the full export, registration, and migration-test chain ([ADR 0043](0043-release-parity-static-gates.md)).
- The stroke-letter fallback is query-time only. Schema v8 and the FTS tokenizer stay as they are; covering `ł` does not require a rebuild.
- The fallback is skipped only when no term has one or two `l` / `L` letters. The eight-combination cap drops the extra combinations. It does not turn the fallback off. Primary hits are all kept. Fallback hits stop once the combined set reaches 100.

## Alternatives considered

- **`simple` tokenizer.** Rejected. ASCII-only case folding breaks Polish (`łódź` vs `Łódź`).
- **Store only `simple` and fold query text in Kotlin.** Rejected. Duplicates SQLite behavior and drifts from how terms are indexed.
- **Server-side or Android SearchManager index.** Rejected. Violates offline-only history privacy.
- **A custom tokenizer that folds `ł` when the row is indexed.** Rejected for this correction. Changing the tokenizer means a new schema migration and an FTS rebuild. Query-time variants cover ASCII lookups of the stroke letter on the existing index.