package com.notcherry.lfm3pocket

/**
 * Shadow-first observation hook for the Reflex Compiler.
 *
 * Records tool decisions into [ReflexStore] and scores SHADOW policies
 * against what actually happens next. It never proposes and never executes:
 * observation only. Failures here must never break tool execution, so the
 * coordinator calls this inside a guard.
 */
class ReflexObserver(
    private val store: ReflexStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val recent = ArrayDeque<ReflexEvent>()
    private var sessionId: String = newSessionId()
    private var lastEventMs: Long = 0L

    @Synchronized
    fun observe(request: ToolRegistry.Request, decision: ReflexDecision) {
        val now = clock()
        if (now - lastEventMs > SESSION_GAP_MS) {
            sessionId = newSessionId()
            recent.clear()
        }
        lastEventMs = now
        val event = ReflexEvent(
            sessionId = sessionId,
            tool = toolName(request),
            arguments = scalarArguments(request),
            decision = decision,
            confirmRisk = ToolCoordinator.risk(request) == ToolCoordinator.Risk.CONFIRM,
            timestampMs = now,
        )
        scoreShadowPolicies(event)
        store.record(event)
        recent.addLast(event)
        while (recent.size > MAX_RECENT) recent.removeFirst()
    }

    private fun scoreShadowPolicies(actualNext: ReflexEvent) {
        if (recent.isEmpty()) return
        val recentList = recent.toList()
        for (policy in store.policies()) {
            if (policy.state != ReflexState.SHADOW) continue
            val maxLen = minOf(recentList.size, policy.steps.size - 1)
            for (len in maxLen downTo 1) {
                val verdict = ReflexCompiler.shadowVerdict(policy, recentList.takeLast(len), actualNext)
                if (!verdict.exception) {
                    store.updatePolicy(ReflexCompiler.recordShadow(policy, verdict))
                    break
                }
            }
        }
    }

    private fun toolName(request: ToolRegistry.Request): String =
        if (request is ToolRegistry.ExternalToolRequest) {
            request.externalWireName
        } else {
            request.tool.wireName
        }

    /** Only short scalar arguments are ever recorded; long text is dropped. */
    private fun scalarArguments(request: ToolRegistry.Request): Map<String, String> =
        request.arguments.entries.mapNotNull { (key, value) ->
            val text = when (value) {
                is String -> value
                is Number, is Boolean -> value.toString()
                else -> null
            }
            if (text != null && text.length <= ReflexStore.MAX_ARGUMENT_CHARS) key to text else null
        }.toMap()

    private fun newSessionId(): String = "s-${clock()}-${(0..9999).random()}"

    companion object {
        const val SESSION_GAP_MS = 15 * 60 * 1000L
        const val MAX_RECENT = 16
    }
}
