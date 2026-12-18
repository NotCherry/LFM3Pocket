package com.notcherry.lfm3pocket

/**
 * Tiny agent-loop anomaly detector: a byte-size reflex under the big model.
 * Watches the sequence of tool calls in one turn and fires once when the loop
 * stops making progress — a period-2/3 cycle (A→B→A→B), the same tool three
 * times in a row, three consecutive errors, or repeated search_tools without
 * a real tool call in between. Pure logic, no dependencies, well under 1 MB.
 *
 * The verdict never executes or blocks a tool by itself: ChatSession turns it
 * into a final-synthesis step with an explicit message, and Approve/Reject
 * flow is untouched.
 */
internal class AgentLoopAnomalyDetector {
    enum class Kind { CYCLE, REPEATED_ERROR, SEARCH_LOOP }

    data class Verdict(val kind: Kind, val detail: String)

    private val sequence = mutableListOf<String>()
    private var consecutiveErrors = 0
    private var searchesSinceTool = 0
    private var fired = false

    /**
     * Records one tool attempt; returns a verdict at most once per turn.
     * [identity] distinguishes calls to the same tool with different arguments:
     * reading four different notes is progress, not a loop.
     */
    @JvmOverloads
    fun record(tool: String, success: Boolean, identity: String = tool): Verdict? {
        if (fired) return null
        sequence += identity
        consecutiveErrors = if (success) 0 else consecutiveErrors + 1
        searchesSinceTool = if (tool == SEARCH_TOOLS) searchesSinceTool + 1 else 0
        val verdict = detect(tool, identity)
        if (verdict != null) fired = true
        return verdict
    }

    private fun detect(tool: String, identity: String): Verdict? = when {
        consecutiveErrors >= MAX_CONSECUTIVE_ERRORS ->
            Verdict(Kind.REPEATED_ERROR, "$consecutiveErrors tool errors in a row")
        searchesSinceTool >= MAX_SEARCHES_WITHOUT_TOOL ->
            Verdict(Kind.SEARCH_LOOP, "$searchesSinceTool search_tools calls without a tool call")
        hasCycle() -> Verdict(Kind.CYCLE, "tool sequence is cycling: ${sequence.takeLast(6).joinToString(" -> ")}")
        sameToolRepeated(identity) -> Verdict(Kind.CYCLE, "$tool called $MAX_SAME_TOOL times in a row")
        else -> null
    }

    private fun sameToolRepeated(identity: String): Boolean =
        sequence.size >= MAX_SAME_TOOL && sequence.takeLast(MAX_SAME_TOOL).all { it == identity }

    private fun hasCycle(): Boolean = (2..3).any { period ->
        sequence.size >= period * 2 &&
            sequence.takeLast(period * 2).let { tail ->
                tail.subList(0, period) == tail.subList(period, period * 2) &&
                    tail.distinct().size > 1
            }
    }

    private companion object {
        const val SEARCH_TOOLS = "search_tools"
        const val MAX_CONSECUTIVE_ERRORS = 3
        const val MAX_SEARCHES_WITHOUT_TOOL = 3
        const val MAX_SAME_TOOL = 3
    }
}
