# ADR 0046 — Bounded tool loop and greeting bypass

- Status: Accepted
- Date: 2026-12-01
- Related: [#370](https://github.com/NotCherry/LFM3Pocket/pull/370), [#368](https://github.com/NotCherry/LFM3Pocket/pull/368), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0033](0033-opt-in-multi-provider-web-search.md), [ADR 0034](0034-reasoning-level-and-history.md), [ADR 0035](0035-local-workspace-deferred-tools-pdf.md), [#369](https://github.com/NotCherry/LFM3Pocket/pull/369) (ADR 0045, open), [`DESIGN.md`](../DESIGN.md) §13

## Context

Web search stays off until the user enables a provider ([ADR 0033](0033-opt-in-multi-provider-web-search.md)). When it is on, a turn can enter the tool loop: a static prompt with a small core tool list, other tools discovered during the turn, and a bounded number of steps ([ADR 0035](0035-local-workspace-deferred-tools-pdf.md)). That path also injects a context line — local time, and which optional capabilities are on — so the model can ground a device or calendar action.

[#368](https://github.com/NotCherry/LFM3Pocket/pull/368) shortened that prompt and the core tool descriptions to speed the first tool-mode turn. On a phone with web search enabled, a standalone greeting then searched the web for the injected context line. The shortened prompt no longer said when a tool is the wrong choice. Hybrid memory made the follow-up expensive: each tool step replayed a cleaned assistant turn, which no longer matched the cached prefix, so the cache fell back to the system-prompt checkpoint ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)) and the turn was prefilled again.

[#370](https://github.com/NotCherry/LFM3Pocket/pull/370) puts the when-to-call guidance back, keeps those greetings on the plain chat path, bounds repeated auto-executed calls, and keeps each in-turn tool step a strict extension of the cached prefix.

Numbers 0044 and 0045 stay reserved for open pull requests [#364](https://github.com/NotCherry/LFM3Pocket/pull/364) and [#369](https://github.com/NotCherry/LFM3Pocket/pull/369). This record is 0046.

## Decision

1. **A standalone greeting or acknowledgement stays on the plain chat path.** A short message that is only a known English or Polish greeting or acknowledgement — including the plain-ASCII spelling of a Polish phrase, and ignoring surrounding sentence punctuation — does not enter the tool loop and does not run web search, even when search is enabled. The reply uses the plain chat prompt. That prompt carries no tool list and no injected context line. The bypass applies while this live conversation is still on the plain chat path. A message longer than that phrase, a turn with a photo or a document, and a conversation that has already switched onto the tool path all stay in the tool loop. A non-greeting switches the conversation onto that path when web search is enabled, or when the message asks for a tool, even if no tool call is emitted. A greeting after that switch stays on the tool path. Clearing the conversation or starting a new one leaves the tool loop. Reopening a saved conversation returns to the tool path when that transcript already contains tool calls.

2. **The tool prompt stays descriptive.** The static tool prompt keeps purpose hints on the core tools, names the categories that stay out of that prompt until the model asks for them, and says when not to call a tool. General conversation and greetings are answered directly. The injected context line is not a search query. Web search, when it is enabled, is for a request that needs current or verified information. [#368](https://github.com/NotCherry/LFM3Pocket/pull/368) removed that guidance to shrink the prompt, and the model searched the context line. [#370](https://github.com/NotCherry/LFM3Pocket/pull/370) restores it. The prompt may stay bounded. A size cut must keep the text that decides whether a tool is called.

3. **Each turn budgets auto-executed tool calls.** On top of the existing step limit ([ADR 0035](0035-local-workspace-deferred-tools-pdf.md)), a turn remembers the auto-executed calls it has already run, including tool discovery. The same call is not run twice: the same tool and the same arguments, ignoring case, spacing, and argument order. Web search has its own per-turn cap, including when the queries differ. When either limit is hit, that call is not run. The loop takes one plain-text synthesis with tool grammar off, then the turn ends. Calls that wait for confirmation sit outside this budget. They still stop for the user. On a document-tainted turn, an outbound search still waits for confirmation of the query ([ADR 0025](0025-taint-aware-tool-confirmation.md)).

4. **Inside a turn, each tool step extends the cached prefix.** The in-flight trace keeps the raw assistant text of that step, including reasoning blocks and the whitespace the model emitted, so the next prompt is a strict extension of the prefix already in the KV cache. Hybrid memory continues from that prefix. It does not roll back to the system-prompt checkpoint on every tool step ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md); background fill of that checkpoint is the open ADR 0045 in [#369](https://github.com/NotCherry/LFM3Pocket/pull/369)). When the raw text contains chat control tokens, a media placeholder, or tool-response markup, the trace keeps the cleaned answer instead, so those tokens are not replayed as the model's own output. The visible answer and the saved transcript still use the cleaned text. Reasoning stays in the rail ([ADR 0034](0034-reasoning-level-and-history.md)). The raw trace lasts for the turn. It is not how history is stored.

## Consequences

- A greeting such as "hi" or "cześć", with search enabled and no attachment, is an ordinary offline reply while the conversation is still on the plain chat path. It does not query the search provider, and the model does not see the context line.
- Shrinking the tool prompt keeps the when-to-call guidance, the purpose hints, and the deferred categories. The #368 regression is why that text stays.
- A turn cannot repeat the same auto-executed call, and it cannot keep searching the web for the rest of the step budget. The user still gets a plain-text answer. Confirmation and taint rules are unchanged.
- Tool steps after the first reuse the prefix already prefilled, including a system-prompt checkpoint filled earlier in the session.
- The same pull request also withholds background system-prompt pre-warm when memory is tight, a trim is recent, or neither web search nor the workspace is on. That gate stays with the pre-warm record (ADR 0045, open in [#369](https://github.com/NotCherry/LFM3Pocket/pull/369)).

## Alternatives considered

- **Keep the shortened prompt from #368.** Rejected. The model treated the injected context line as a search query on a greeting. Prompt-size work must not strip the guidance that governs when tools are called.
- **Answer greetings inside the tool loop and rely on the prompt alone.** Rejected. The prompt is guidance. A standalone greeting is not a tool request, and it should not pay for the tool prompt or a search.
- **Allow repeated searches until the step limit.** Rejected. The model repeated one query. The step limit remains. The per-turn budget stops the repetition and forces a plain answer.
- **Store the cleaned assistant text in the in-turn trace.** Rejected. The cleaned text is not the prefix the cache holds, so hybrid memory drops back to the system-prompt checkpoint and prefills the turn again.
