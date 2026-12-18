package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflexStoreTest {
    private var json = ""
    private val store = ReflexStore({ json }, { json = it })

    private fun event(session: String, tool: String, ts: Long): ReflexEvent = ReflexEvent(
        sessionId = session,
        tool = tool,
        arguments = mapOf("query" to "weather"),
        decision = ReflexDecision.APPROVED,
        timestampMs = ts,
    )

    private fun seedRepeatedTask() {
        for (session in 1..6) {
            store.record(event("s$session", "weather", session * 1000L))
            store.record(event("s$session", "timer", session * 1000L + 1))
        }
    }

    @Test
    fun recordsAndCapsEventsDroppingLongArguments() {
        val long = event("s1", "note_create", 1).copy(
            arguments = mapOf("text" to "x".repeat(500), "title" to "ok"),
        )
        store.record(long)
        val recorded = store.events().single()
        assertEquals(mapOf("title" to "ok"), recorded.arguments)
        repeat(ReflexStore.MAX_EVENTS + 10) { store.record(event("s$it", "weather", it.toLong())) }
        assertEquals(ReflexStore.MAX_EVENTS, store.events().size)
    }

    @Test
    fun refreshCompilesCandidateAndPreservesShadowState() {
        seedRepeatedTask()
        val candidates = store.refreshCandidates(nowMs = 100)
        assertEquals(1, candidates.size)
        assertEquals(ReflexState.CANDIDATE, candidates[0].state)
        val shadow = ReflexCompiler.startShadow(candidates[0])
            .copy(shadowAgreements = 3)
        store.updatePolicy(shadow)
        val refreshed = store.refreshCandidates(nowMs = 200)
        assertEquals(ReflexState.SHADOW, refreshed[0].state)
        assertEquals(3, refreshed[0].shadowAgreements)
        assertEquals(shadow.version, refreshed[0].version)
    }

    @Test
    fun corruptJsonLoadsAsEmpty() {
        json = "{not json"
        assertTrue(store.events().isEmpty())
        assertTrue(store.policies().isEmpty())
    }

    @Test
    fun clearTracesKeepsPolicies() {
        seedRepeatedTask()
        store.refreshCandidates(nowMs = 100)
        store.clearTraces()
        assertTrue(store.events().isEmpty())
        assertEquals(1, store.policies().size)
    }
}
