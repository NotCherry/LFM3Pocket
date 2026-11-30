# ADR 0020 — Attached documents are untrusted and cannot propose tools

- Status: Accepted (reconstructed retrospectively); amended by [ADR 0025](0025-taint-aware-tool-confirmation.md) and [ADR 0035](0035-local-workspace-deferred-tools-pdf.md)
- Date: 2026-11-19
- Related: [#223](https://github.com/NotCherry/LFM3Pocket/pull/223), [#166](https://github.com/NotCherry/LFM3Pocket/issues/166)
- Amended: 2026-11-25 ([ADR 0025](0025-taint-aware-tool-confirmation.md), [#326](https://github.com/NotCherry/LFM3Pocket/pull/326) point 3 — document turns use taint-aware confirmation instead of blocking every tool)
- Amended: 2026-11-25 ([ADR 0035](0035-local-workspace-deferred-tools-pdf.md), [#326](https://github.com/NotCherry/LFM3Pocket/pull/326) point 4 — on-device PDF text extraction)

## Context

The user can attach a local document and ask about it. The file is chosen on device. Its text can contain anything, including text shaped like a tool call. Treating that text as the model’s own proposal would let a document approve work the user did not ask for.

## Decision

1. **Local only.** Document bytes are read from the user’s selection into a bounded excerpt for the prompt. They are not uploaded.
2. **Untrusted.** The excerpt is context, with the file name so the reply can cite it. It is not user authority and not a model proposal.
3. **No tools from that turn.** A turn that included document context does not turn assistant text into tool proposals. A later turn without a document can propose tools again, under the normal confirmation rules. Amended by [ADR 0025](0025-taint-aware-tool-confirmation.md): the same turn may read local notes and may propose a write, and every write or outbound network tool waits for confirmation. The excerpt stays untrusted and still cannot authorize a tool.
4. **Fail closed on the file.** A file the app cannot read as text, or one past the size cap, fails with an error and is not attached. Amended by [ADR 0035](0035-local-workspace-deferred-tools-pdf.md): PDF text is extracted on device into that same bounded excerpt. A PDF with no extractable text is not attached.

## Consequences

- A document that says “approve” or contains tool JSON does not create a proposal.
- The model can still quote or summarize the document in its reply.
- Very large files and unsupported types are refused instead of being attached. The caps stay in the reader.

## Alternatives considered

- **Let the model propose tools while quoting the document, and rely on confirmation.** Rejected. Confirmation still shows a proposal the document planted. This decision removes that proposal.
- **Upload the file for extraction.** Rejected. The product stays on device.
