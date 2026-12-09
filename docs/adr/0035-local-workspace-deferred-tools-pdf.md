# ADR 0035 — Local workspace vault, deferred tools, and on-device PDF text

- Status: Accepted (reconstructed retrospectively)
- Date: 2026-11-25
- Amended: 2026-12-01 ([#370](https://github.com/NotCherry/LFM3Pocket/pull/370), [#372](https://github.com/NotCherry/LFM3Pocket/pull/372), [ADR 0046](0046-bounded-tool-loop-and-greeting-bypass.md): fast-chat greeting bypass, canonical deduplication and per-turn web-search cap with forced plain-text synthesis, and budgeted raw-prefix preservation inside multi-step tool traces)
- Amended: 2026-12-06 ([#388](https://github.com/NotCherry/LFM3Pocket/pull/388), [ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md): added confirmed non-overwriting `fs_write` with dot-segment protection and scrollable preview, plus bounded direct promotion of `<= 4` enabled external/MCP tools within a 4,096-byte schema budget)
- Amended: 2026-12-07 ([#396](https://github.com/NotCherry/LFM3Pocket/pull/396): §3 notes that a few enabled MCP or shortcut tools may be offered directly under ADR 0055)
- Related: [#326](https://github.com/NotCherry/LFM3Pocket/pull/326), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0020](0020-untrusted-local-documents.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0046](0046-bounded-tool-loop-and-greeting-bypass.md), [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md)

## Context

Users keep notes in a folder they already sync themselves (Obsidian, Syncthing, or any other directory). Hanami needed to read and edit that folder without uploading it, and without putting every device, calendar, and file tool into the static system prompt.

The static prompt is the prefix whose KV cache is reused across turns ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)). Growing it with the full tool list makes every turn re-prefill. Attached files were plain text only; [ADR 0020](0020-untrusted-local-documents.md) left PDF extraction out of scope, so a PDF could not be discussed on device.

## Decision

1. **One folder, chosen by the user.** Settings stores a Storage Access Framework tree grant for a single directory and can revoke it. Workspace tools see only paths inside that tree. Absolute paths, parent-directory traversal, and other escapes are rejected. Nothing in the folder is uploaded.
2. **Reads may run; writes wait.** Listing, searching, and reading files may run inside the bounded tool loop when a folder is mounted. Creating, appending, editing, and deleting always stop for an explicit confirmation that shows the change. Edits show the replacement that will be applied.
3. **Most tools stay out of the static prompt.** The always-present set is small: tool discovery, the clock, a timer, creating a calendar event, and — only when that capability is actually on — web search and the workspace read/create tools. Core tool schemas retain concise natural-language parameter hints so small on-device models do not hallucinate arguments from turn metadata. Everything else is discovered by a search over keywords and then added for that turn. A few enabled MCP or shortcut tools may be offered directly, within a small count and schema budget; a larger set stays discoverable ([ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md)). A spoken one-pass voice turn lists the enabled device and calendar tools directly, because that path has no follow-up turn in which to discover them.
4. **Tool calls are constrained only once they start.** Ordinary prose is sampled without a grammar. When the model begins a tool call, function names and parameter keys are limited to the tools loaded for that turn. Discovering more tools widens that set. The constraint does not pick argument values and does not replace confirmation.
5. **PDF text is read on device.** A shared or attached PDF is extracted locally into the same bounded, untrusted excerpt as a text file ([ADR 0020](0020-untrusted-local-documents.md), as amended). There is no cloud OCR. A PDF that is encrypted, image-only, or over the size cap does not become a successful attachment. Extraction is memory-capped. This amends ADR 0020 point 4, which had excluded PDF extraction. Tool use on that turn still follows taint-aware confirmation ([ADR 0025](0025-taint-aware-tool-confirmation.md)).
6. **Fast-chat vs tool-mode routing.** Before tool mode has been engaged in a session, standalone casual greetings, thanks, and farewells with no prompt-attached documents or media (excluding voice recordings already consumed by ASR) bypass tool mode and web search so they answer directly on the short chat prompt without exposing `<tools>` or `[Context: ...]` metadata. Turns with documents or attached media always stay on normal tool-mode routing so taint-aware confirmation ([ADR 0025](0025-taint-aware-tool-confirmation.md)) is never bypassed in favor of an unguarded web prefetch. Short affirmative or negative answers (such as `"yes"`, `"tak"`, `"ok"`) are intentionally excluded from the bypass so replies to an assistant follow-up question can still engage tools. Once tool mode has been engaged in a session (or restored from history containing tool calls), it stays sticky for the remainder of that conversation to keep the system-prompt KV prefix stable across turns; follow-up greetings inside an already-engaged session therefore remain in tool mode and rely on system-prompt guidance and point 7's loop guards rather than switching back to the short chat prefix.
7. **Anti-runaway guards and bounded in-turn KV traces.** Inside the bounded tool loop, auto-executed tool calls are canonically deduplicated per turn and outbound web searches are capped per turn. Repeating an identical call or exceeding the search cap skips execution, informs the model via `<tool_response>`, and forces a final plain-text synthesis step with tool grammar disabled. To preserve hybrid KV prefix reuse across tool steps without risking context overflow on long `<think>` chains, in-flight tool traces keep raw assistant output only within a conservative per-step and per-turn budget, falling back to cleaned tool-call markup when exceeded. This deliberately favors context safety over KV reuse: in-turn KV continuity applies primarily when reasoning is off or concise, whereas long reasoning chains shed `<think>` from the trace at the cost of rolling back to the system-prompt checkpoint.

## Consequences

- Notes stay in the user’s folder and keep working in airplane mode. Revoking the folder disables the file tools.
- The static prompt stays stable, so multi-turn KV reuse still applies when the enabled core set does not change.
- A model can propose a write from a PDF or a note, and the user sees the change before it lands. A document cannot silently edit the vault or send its text off the device.
- Standalone greetings never burn a tool-mode prefill or hallucinate web searches on local-clock context, while duplicate or runaway searches terminate deterministically into a plain-text reply.
- Voice commands do not depend on a discovery round trip. The chat prompt does.
- Scanned PDFs yield no text. Users are not offered an online OCR fallback.

## Alternatives considered

- **Put every tool in the system prompt.** Rejected. It defeats prefix reuse on the phones this app targets.
- **App-private notes instead of a user folder.** Rejected. The point is to work in the vault the user already has.
- **Auto-apply file edits.** Rejected. Writes are side effects and stay behind confirmation, including when the model is summarizing an attachment.
- **Upload PDFs for extraction.** Rejected in [ADR 0020](0020-untrusted-local-documents.md). Extraction stays on device.
