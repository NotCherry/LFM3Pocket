package com.notcherry.lfm3pocket

import java.util.regex.Pattern

/**
 * Strips thinking / Omni template junk from assistant text and extracts optional reasoning (U06).
 * Apply at session→UI boundary (stream emit + finish). Answer body must never retain tag markers.
 */
object ThinkingSanitizer {
    private val CLOSED_THINK: Pattern = Pattern.compile("(?s)<think>(.*?)</think>")
    private val IM_START: Pattern = Pattern.compile("<\\|im_start\\|>\\w*")
    private val TRAILING_SPACE_BEFORE_NEWLINE = Regex("[ \\t]+\\n")
    private val EXCESS_BLANK_LINES = Regex("\\n{3,}")
    private const val THINK_OPEN = "<think>"
    private const val THINK_CLOSE = "</think>"

    class Cleaned(answer: String?, reasoning: String?) {
        @JvmField
        val answer: String = answer ?: ""

        /** Null when empty after trim. */
        @JvmField
        val reasoning: String? = if (reasoning.isNullOrEmpty()) null else reasoning
    }

    @JvmStatic
    fun clean(raw: String?): Cleaned = clean(raw, false)

    /**
     * Cleans raw assistant output. When [prefilledThink] is true, the prompt itself opened
     * `<think>` before generation began, so tokens up to the first `</think>` (or all
     * streamed tokens until `</think>` arrives) are extracted as reasoning.
     */
    @JvmStatic
    fun clean(raw: String?, prefilledThink: Boolean): Cleaned {
        if (raw.isNullOrEmpty()) return Cleaned("", null)
        val reasoning = StringBuilder()
        var work = if (prefilledThink && !startsWithThinkOpen(raw)) THINK_OPEN + raw else raw

        val closed = CLOSED_THINK.matcher(work)
        val withoutClosed = StringBuffer()
        var foundClosed = false
        while (closed.find()) {
            foundClosed = true
            appendReasoning(reasoning, closed.group(1))
            closed.appendReplacement(withoutClosed, "")
        }
        closed.appendTail(withoutClosed)
        work = withoutClosed.toString()

        // If no paired <think>...</think> block existed, a stray </think> outside code/backticks
        // means the opening tag was dropped upstream; never swallow prose before `</think>` or a
        // fenced code example discussing the tag.
        var open = work.indexOf(THINK_OPEN)
        val close = work.indexOf(THINK_CLOSE)
        val closePrecedesOpen = open < 0 || close < open
        val unmatchedClose = !foundClosed && close >= 0 && closePrecedesOpen
        if (unmatchedClose && !isInsideCodeOrBackticks(work, close)) {
            appendReasoning(reasoning, work.substring(0, close))
            work = work.substring(close + THINK_CLOSE.length)
            open = work.indexOf(THINK_OPEN)
        }
        if (open >= 0) {
            appendReasoning(reasoning, work.substring(open + THINK_OPEN.length))
            work = work.substring(0, open)
        }
        work = work.replace(THINK_CLOSE, "")
        work = stripTemplateJunk(work)
        work = collapseBlankLines(work).trim { it <= ' ' }

        val rawReason = reasoning.toString().trim { it <= ' ' }
        val cleanReason =
            if (ModelToolBridge.containsToolMarkup(rawReason) ||
                rawReason.contains("<parameter=") ||
                rawReason.contains("</tool_call>")
            ) {
                ModelToolBridge.stripToolCallMarkup(rawReason)
            } else {
                rawReason
            }
        return Cleaned(work, cleanReason.ifEmpty { null })
    }

    private fun isInsideCodeOrBackticks(value: String, index: Int): Boolean {
        val before = value.substring(0, index)
        val fenceCount = Regex("```").findAll(before).count()
        if (fenceCount % 2 == 1) return true
        val inlineTicks = before.count { it == '`' }
        return inlineTicks % 2 == 1
    }

    private fun startsWithThinkOpen(value: String): Boolean {
        var i = 0
        while (i < value.length && Character.isWhitespace(value[i])) i++
        return value.startsWith(THINK_OPEN, i)
    }

    /** True if the visible answer still contains thinking or known special-token markers. */
    @JvmStatic
    fun containsRawMarkers(answer: String?): Boolean {
        if (answer.isNullOrEmpty()) return false
        val hasThink = answer.contains(THINK_OPEN) || answer.contains(THINK_CLOSE)
        return hasThink || answer.contains("<|") || answer.contains("<__media__>")
    }

    private fun appendReasoning(reasoning: StringBuilder, chunk: String?) {
        val trimmed = chunk?.trim { it <= ' ' } ?: ""
        if (trimmed.isEmpty()) return
        if (reasoning.isNotEmpty()) reasoning.append('\n')
        reasoning.append(trimmed)
    }

    private fun stripTemplateJunk(value: String): String {
        val stripped = value
            .replace("<|mixed_start|>", "")
            .replace("<|mixed_end|>", "")
            .replace("<|audio_start|>", "")
            .replace("<|audio_end|>", "")
            .replace("<|startoftext|>", "")
            .replace("<|im_end|>", "")
            .replace("<__media__>", "")
        return IM_START.matcher(stripped).replaceAll("")
    }

    private fun collapseBlankLines(value: String): String =
        value
            .replace(TRAILING_SPACE_BEFORE_NEWLINE, "\n")
            .replace(EXCESS_BLANK_LINES, "\n\n")
}
