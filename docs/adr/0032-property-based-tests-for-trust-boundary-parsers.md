# ADR 0032 — Property-based tests for trust-boundary parsers

- Status: Accepted — implemented in [#351](https://github.com/NotCherry/LFM3Pocket/pull/351)
- Date: 2026-11-29
- Related: [#351](https://github.com/NotCherry/LFM3Pocket/pull/351), [#350](https://github.com/NotCherry/LFM3Pocket/pull/350), [ADR 0020](0020-untrusted-local-documents.md), [ADR 0023](0023-layered-test-timeouts.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md), [`TESTING.md`](../TESTING.md), [`DESIGN.md`](../DESIGN.md)
- Amended by: [ADR 0044](0044-mcp-protocol-version-negotiation.md) (2026-11-29, [#350](https://github.com/NotCherry/LFM3Pocket/pull/350) — incremental event streams, concatenated `data:` fields, responses matched by id)

## Context

A few parsers sit on a trust boundary. A workspace path must stay inside the vault. Tool arguments arrive as JSON. An MCP response may arrive as an event stream whose payload has to be extracted. Markdown is rendered in the transcript. An attached document is cut into bounded chunks before it is treated as untrusted context ([ADR 0020](0020-untrusted-local-documents.md)).

A crash, an escaped path, an unbounded parse, or a chunk that splits a character is a product bug. Example tests cover cases someone already thought of. They do not show that the parser still holds when the input varies.

Those parsers also sit under policies that assume they fail closed. [ADR 0025](0025-taint-aware-tool-confirmation.md) requires confirmation when a turn is tainted by a document or by external tool data. Confirmation only sees what the parser already accepted, so a throw or an accept past the parser's bounds breaks the boundary first. [ADR 0023](0023-layered-test-timeouts.md) already bounds every suite, so a generative test has to live inside that policy. [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md) says new tests are Kotlin. It does not call for a new test framework.

The screen recipe for Markdown requires a parse that shows plain text and does not crash the turn list ([`DESIGN.md`](../DESIGN.md) §8). The same document states, in its own paragraph, the property-based invariants for every trust-boundary parser. This record is how those invariants are held.

## Decision

Trust-boundary parsers are covered by seeded, reproducible property-based tests. The parsers in scope are the workspace path jail, strict tool JSON parsing, MCP event-payload extraction, Markdown parsing, and document chunking.

The tests run on a small in-house harness. It has no dependencies of its own and sits on the existing JUnit 4 suite. New tests are Kotlin ([ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md)). The harness draws from a seeded random source. A failure prints the seed that reproduces it.

Each parser is held to invariants:

1. **No crash on hostile input.** An unexpected exception is a failure. A documented rejection — a path or a JSON value the parser refuses — is expected.
2. **Path jail.** A path the jail accepts stays inside the workspace: no absolute path, no parent segment, and no path over the length bound. Input the jail classifies as hostile is rejected.
3. **Bounded parsing.** Tool JSON is either rejected or accepted inside its length, depth, and breadth bounds. A value that is accepted round-trips through the compact form. MCP event extraction does not throw. On the framing this decision shipped with, the payload is the last well-formed single-line `data:` field, and a later field replaces an earlier one. Multi-line `data:` fields, which the event-stream specification concatenates, are outside this property. Amended by [ADR 0044](0044-mcp-protocol-version-negotiation.md): [#350](https://github.com/NotCherry/LFM3Pocket/pull/350) updated these properties with the parser. Successive `data:` fields in one event are concatenated. The accepted message is a client response whose id matches the request. An interleaved notification or server request is not that response.
4. **Code-point-safe chunking.** No chunk exceeds its limit. Chunking never splits a code point. Non-whitespace content that remains after normalization is preserved across the chunks.
5. **Plain Markdown rendering.** Text that is not markup is preserved in the plain rendering.

Pull-request runs use a moderate iteration count. Scheduled runs use a larger count and a varying global seed, and that seed is logged. The counts, the seed controls, and how to replay a failure stay in [`TESTING.md`](../TESTING.md).

Property tests fall under the layered timeout policy ([ADR 0023](0023-layered-test-timeouts.md)). Each property case has a per-test ceiling shorter than the suite timeout. That ceiling bounds one case. The cases share one suite, so their combined runtime — at the scheduled iteration budget, which is the larger of the two — must finish inside the suite timeout with margin. A ceiling that is legal for a single case can still, summed across every property case, outlast the suite and let the outer kill win. Growing the set of cases or raising the scheduled budget means lowering the per-test ceiling or the iteration budget together. The ceilings and the budgets stay in [`TESTING.md`](../TESTING.md).

[#351](https://github.com/NotCherry/LFM3Pocket/pull/351) implemented this decision. The chunking invariant was already broken for UTF-16 surrogate pairs: a boundary could split a code point or step past the chunk limit. That bug was fixed in the same change. The property tests lock the invariant.

## Consequences

- A green run shows that the invariants held for the seeds and the iteration budget of that run.
- A failure names a seed, and replaying that seed is how the failure is debugged. Scheduled runs change the global seed so later runs see new inputs. The seed used on a scheduled run is logged.
- The harness sits beside example-based tests. A known bug still gets a direct test. Properties cover the combinations a fixed list does not enumerate.
- The harness itself is covered by the same suite, so a broken seed or iteration control fails there.
- A new trust-boundary parser grows the same kind of seeded properties, on this harness.
- Generative tests add JVM time. The pull-request budget stays moderate. The scheduled budget is larger, and the sum of every property case at that budget stays inside the suite timeout with margin ([ADR 0023](0023-layered-test-timeouts.md)). Raising the budget or adding cases means realigning the per-test ceiling with that suite timeout.
- The MCP properties follow the incremental stream contract in [ADR 0044](0044-mcp-protocol-version-negotiation.md). [#350](https://github.com/NotCherry/LFM3Pocket/pull/350) updated them with the parser: multi-line `data:` fields are in scope, and a returned message matches the request id.
- When a parser's contract changes, its properties change with it. The tests describe the current boundary.

## Alternatives considered

- **Jazzer on JUnit 5.** Jazzer's fuzz tests need JUnit 5 (Jupiter). Keeping the existing JUnit 4 suite would also mean running the vintage engine. Rejected. A coverage-guided loop is not worth a test-framework migration for these pure parsers. A seeded random harness on JUnit 4 reproduces a failure and adds no test dependency.
- **A third-party property library (jqwik, kotest-property).** jqwik is a JUnit 5 engine. kotest-property brings its own test style and its own dependencies. Rejected for the same reason. The generators these parsers need are small enough to live in-tree, on the suite the project already runs.
- **Example tests only.** Rejected. The surrogate-pair chunking bug sat outside the examples that already existed. Hostile paths, nested JSON, and event framing fail in combinations a fixed list does not hold.
