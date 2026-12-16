package com.notcherry.lfm3pocket

import java.util.Locale
import java.util.TreeMap

/**
 * Pure trace/tool helpers extracted verbatim from ChatSession (Kotlin-first
 * batch 58).
 *
 * Bodies preserve the original Java semantics exactly, including Java
 * `trim()` (only chars <= ' ' are removed, so e.g. a non-breaking space
 * survives) and `toLowerCase(Locale.ROOT)` key/value normalization.
 * ChatSession keeps thin static delegates with the original signatures, so
 * call sites are unchanged. The raw-trace budget constants live here;
 * ChatSession re-exports them under their original names.
 */
internal object ChatSessionTrace {
    // Sized against the 8192-token mobile context (~300–400 tok/step, ~900–1200 tok/turn):
    // preserves KV prefix reuse for concise/no-think tool steps while guaranteeing long
    // AUTO/HIGH reasoning chains fall back to cleaned tool markup instead of overflowing context.
    const val MAX_RAW_TRACE_STEP_CHARS = 1200
    const val MAX_RAW_TRACE_TOTAL_CHARS = 3600

    /**
     * Replaces the latest matching row in [list] with [call] (matched by
     * non-empty id, or by a still-pending row for the same tool), or appends
     * [call] when nothing matches and [appendIfMissing] is set. Returns
     * whether the list was mutated.
     */
    @Suppress("ReturnCount", "ComplexCondition") // Verbatim Java match condition and returns.
    @JvmStatic
    fun mergeToolCall(
        list: MutableList<ChatSnapshot.ToolCall>,
        call: ChatSnapshot.ToolCall,
        appendIfMissing: Boolean,
    ): Boolean {
        for (j in list.size - 1 downTo 0) {
            val existing = list[j]
            if ((call.id.isNotEmpty() && call.id == existing.id) ||
                (existing.pending && existing.toolName == call.toolName)
            ) {
                list[j] = call
                return true
            }
        }
        if (appendIfMissing) {
            list.add(call)
            return true
        }
        return false
    }

    @JvmStatic
    fun appendToolTurn(
        trace: StringBuilder,
        assistantCall: String?,
        toolResult: String?,
    ) {
        trace
            .append("<|im_start|>assistant\n")
            .append(assistantCall ?: "")
            .append("<|im_end|>\n")
            .append("<|im_start|>tool\n<tool_response>\n")
            .append(toolResult ?: "")
            .append("\n</tool_response><|im_end|>\n")
    }

    /**
     * Preserves the exact raw assistant tokens emitted during an in-flight tool step (including
     * any `<think>...</think>` prefix and leading/trailing whitespace) while within the
     * per-step and per-turn trace budget, so the next tool step strictly extends
     * `native.cpp`'s cached token prefix instead of rolling hybrid LFM3 KV back to the
     * system prompt checkpoint. Falls back to [cleanedStep] once the raw trace budget is
     * exceeded so long reasoning chains cannot overflow context or bloat prefill.
     */
    @Suppress("ReturnCount", "ComplexCondition") // Verbatim Java guard returns and marker check.
    @JvmStatic
    fun rawStepForKvTrace(
        rawGenerated: String?,
        cleanedStep: String?,
        reasoningLevel: ReasoningLevel?,
        existingTraceAssistantChars: Int,
    ): String {
        val safeClean = cleanedStep ?: ""
        if (rawGenerated.isNullOrEmpty()) {
            return safeClean
        }
        if (rawGenerated.contains("<|") ||
            rawGenerated.contains("<__media__>") ||
            rawGenerated.contains("<tool_response>") ||
            rawGenerated.contains("</tool_response>")
        ) {
            return safeClean
        }
        val level = reasoningLevel ?: ReasoningLevel.AUTO
        val candidate = level.promptPrefix() + rawGenerated
        if (candidate.length > MAX_RAW_TRACE_STEP_CHARS ||
            existingTraceAssistantChars + candidate.length > MAX_RAW_TRACE_TOTAL_CHARS
        ) {
            return safeClean
        }
        return candidate
    }

    /**
     * Stable dedup key for an auto-executed tool call: wire name plus
     * arguments sorted by Java-trimmed, ROOT-lowercased key, with values
     * stringified the same way. Later entries win on normalized-key
     * collisions, exactly as the original TreeMap puts did.
     */
    @JvmStatic
    fun canonicalToolCallKey(req: ToolRegistry.Request): String {
        val wire = ToolCoordinator.wireName(req)
        if (req.arguments.isEmpty()) return wire
        val sorted = TreeMap<String, String>()
        for (e in req.arguments.entries) {
            // Java skipped null keys; the map type says non-null, but a
            // Java-built argument map can still carry one at runtime.
            val key: String? = e.key
            if (key == null) continue
            val value = e.value
            val normalized =
                if (value == null) {
                    ""
                } else {
                    value.toString().trim { it <= ' ' }.lowercase(Locale.ROOT)
                }
            sorted[key.trim { it <= ' ' }.lowercase(Locale.ROOT)] = normalized
        }
        val sb = StringBuilder(wire)
        for (e in sorted.entries) {
            sb
                .append('\u0000')
                .append(e.key)
                .append('=')
                .append(e.value)
        }
        return sb.toString()
    }
}
