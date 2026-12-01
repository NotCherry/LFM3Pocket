# ADR 0045 — Background system-prompt KV pre-warm after model load

- Status: Accepted
- Date: 2026-12-01
- PR: #368
- Related: [#368](https://github.com/NotCherry/LFM3Pocket/pull/368), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0016](0016-runtime-policy-owner-thread.md), [`PERF_ARM64.md`](../PERF_ARM64.md)

## Context

On mid-range arm64 phones, time-to-first-token on the first turn is dominated by prefilling the static system prompt: the hidden assistant prose plus the always-loaded core tool catalog. That prefix is the same on every fresh tool turn. [ADR 0001](0001-arm64-dotprod-and-kv-residency.md) already keeps a text session so a shared prefix can be reused, including one bounded sliding-window system-prompt checkpoint for hybrid models. Until the first turn, that cache is empty, so the user pays the prefill while waiting for the first token.

The same prompt had grown with tool descriptions. A shorter static prompt cuts that prefill whether or not a warm cache is ready. Tool names, parameters, and the safety rules those tools rely on are a contract.

## Decision

After the model finishes loading, and only once the UI has already been told the model is ready, Hanami may prefill the static system-prompt prefix into the KV cache in the background and save the system-prompt checkpoint from [ADR 0001](0001-arm64-dotprod-and-kv-residency.md). Ready is already on screen, and the pre-warm stays off the loading and busy states. It is best-effort: a failure is ignored and the model stays loaded.

1. **Inference worker.** The prefill runs on the inference worker. It stays off the thread that owns runtime policy ([ADR 0016](0016-runtime-policy-owner-thread.md)). If that worker is already decoding, the pre-warm does not wait; it skips.
2. **No active conversation.** It starts only when no conversation is in progress and the transcript is still empty. If the KV cache already holds tokens, the pre-warm leaves that cache untouched. If the same prefix is already cached, it leaves that cache in place.
3. **Same prefix as a real turn.** The warmed text is the static system prefix a fresh tool turn starts with: assistant prose and the core tool catalog, wrapped the same way. The conversation, a summary, and attachments stay outside that prefix. Tokenization matches generation, and the text session is prepared the same way a real turn would be, including whether prompt lookup is on. A turn that begins with that prefix can reuse the cache.
4. **Abortable.** A user submission, a change to inference settings, a memory trim that drops the text session, or a model unload aborts the pre-warm immediately, including one that is queued and has not started. On abort, the partial KV is discarded. The allocated context and the persistent threadpools stay warm, and the runtime is not left in a cancelled state for the work that follows.
5. **Compact static prompt.** The static system prompt is kept compact as a performance budget. Prose and tool descriptions may be tightened. Tool names, parameter names, types, enums, required fields, and the safety rules stay intact: tool, file, and web output stays untrusted; the model does not claim an action succeeded before a tool result; a tool that is not in the prompt yet is looked up before it is called.

## Consequences

- The first turn is faster when the pre-warm finishes before the user sends, because the static prefix is already in the cache and the system-prompt checkpoint is already saved. A smaller static prompt shortens the prefill when the warm-up loses that race or never runs. Measured tok/s stays in [`PERF_ARM64.md`](../PERF_ARM64.md).
- KV for that prefix can become resident earlier than a first turn: right after load, while the user is still idle. [ADR 0001](0001-arm64-dotprod-and-kv-residency.md) still holds. KV is not a guaranteed idle resident. Trim, unload, and the other session-release paths in that record still drop it, and an aborted pre-warm drops the partial cache.
- Load does extra inference work. That work stays cancellable and does not delay ready or a real turn. A pre-warm that fails leaves the model loaded and does not publish a partial cache as a conversation.

## Alternatives considered

- **Prefill the prefix synchronously before reporting ready.** Rejected. It would hold the loading state for the same work the first turn used to pay, which is the delay this record moves off the user's wait.
- **No pre-warm.** Rejected as the only approach. The compact prompt still helps, and a cold first turn on a mid-range phone still prefills the whole static prefix while the user waits.
- **Persist the KV cache to disk.** Rejected. The cache is valid only for the loaded weights, the tokenization, and the exact prefix, and [ADR 0001](0001-arm64-dotprod-and-kv-residency.md) already treats KV as session state that trim and unload drop. Rebuilding it in memory after load stays abortable and matches a live turn.
