# ADR 0035 — Local workspace vault, deferred tools, and on-device PDF text

- Status: Accepted (reconstructed retrospectively)
- Date: 2026-11-25
- Related: [#326](https://github.com/NotCherry/LFM3Pocket/pull/326), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0020](0020-untrusted-local-documents.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md)

## Context

Users keep notes in a folder they already sync themselves (Obsidian, Syncthing, or any other directory). Hanami needed to read and edit that folder without uploading it, and without putting every device, calendar, and file tool into the static system prompt.

The static prompt is the prefix whose KV cache is reused across turns ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)). Growing it with the full tool list makes every turn re-prefill. Attached files were plain text only; [ADR 0020](0020-untrusted-local-documents.md) left PDF extraction out of scope, so a PDF could not be discussed on device.

## Decision

1. **One folder, chosen by the user.** Settings stores a Storage Access Framework tree grant for a single directory and can revoke it. Workspace tools see only paths inside that tree. Absolute paths, parent-directory traversal, and other escapes are rejected. Nothing in the folder is uploaded.
2. **Reads may run; writes wait.** Listing, searching, and reading files may run inside the bounded tool loop when a folder is mounted. Creating, appending, editing, and deleting always stop for an explicit confirmation that shows the change. Edits show the replacement that will be applied.
3. **Most tools stay out of the static prompt.** The always-present set is small: tool discovery, the clock, a timer, creating a calendar event, and — only when that capability is actually on — web search and the workspace read/create tools. Everything else is discovered by a search over keywords and then added for that turn. A spoken one-pass voice turn lists the enabled device and calendar tools directly, because that path has no follow-up turn in which to discover them.
4. **Tool calls are constrained only once they start.** Ordinary prose is sampled without a grammar. When the model begins a tool call, function names and parameter keys are limited to the tools loaded for that turn. Discovering more tools widens that set. The constraint does not pick argument values and does not replace confirmation.
5. **PDF text is read on device.** A shared or attached PDF is extracted locally into the same bounded, untrusted excerpt as a text file ([ADR 0020](0020-untrusted-local-documents.md), as amended). There is no cloud OCR. A PDF that is encrypted, image-only, or over the size cap does not become a successful attachment. Extraction is memory-capped. This amends ADR 0020 point 4, which had excluded PDF extraction. Tool use on that turn still follows taint-aware confirmation ([ADR 0025](0025-taint-aware-tool-confirmation.md)).

## Consequences

- Notes stay in the user’s folder and keep working in airplane mode. Revoking the folder disables the file tools.
- The static prompt stays stable, so multi-turn KV reuse still applies when the enabled core set does not change.
- A model can propose a write from a PDF or a note, and the user sees the change before it lands. A document cannot silently edit the vault or send its text off the device.
- Voice commands do not depend on a discovery round trip. The chat prompt does.
- Scanned PDFs yield no text. Users are not offered an online OCR fallback.

## Alternatives considered

- **Put every tool in the system prompt.** Rejected. It defeats prefix reuse on the phones this app targets.
- **App-private notes instead of a user folder.** Rejected. The point is to work in the vault the user already has.
- **Auto-apply file edits.** Rejected. Writes are side effects and stay behind confirmation, including when the model is summarizing an attachment.
- **Upload PDFs for extraction.** Rejected in [ADR 0020](0020-untrusted-local-documents.md). Extraction stays on device.
