package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReflexCompilerTest {
    private fun trace(
        session: String,
        query: String,
        noteTitle: String,
        startMs: Long,
        decision: ReflexDecision = ReflexDecision.APPROVED,
    ): List<ReflexEvent> = listOf(
        ReflexEvent(session, "fs_search", mapOf("query" to query, "folder" to "vault"),
            decision, confirmRisk = false, timestampMs = startMs),
        ReflexEvent(session, "fs_read", mapOf("path" to "vault/$query.md"),
            decision, confirmRisk = false, timestampMs = startMs + 1),
        ReflexEvent(session, "note_create", mapOf("title" to noteTitle, "folder" to "vault"),
            decision, confirmRisk = true, timestampMs = startMs + 2),
    )

    private fun repeatedTraces(count: Int): List<ReflexEvent> =
        (0 until count).flatMap { i ->
            trace("s$i", "topic$i", "Note $i", startMs = i * 100L)
        }

    @Test
    fun compilesRepeatedSequenceIntoMicroPolicy() {
        val policy = ReflexCompiler.compile(repeatedTraces(9), nowMs = 42L)
        assertNotNull(policy)
        policy!!
        assertEquals(listOf("fs_search", "fs_read", "note_create"), policy.steps.map { it.tool })
        assertEquals(9, policy.support)
        assertTrue("policy must be tiny, was ${policy.sizeBytes}", policy.sizeBytes < 10_000)
        assertTrue(policy.sizeBytes <= ReflexCompiler.MAX_POLICY_BYTES)
        assertEquals(ReflexState.CANDIDATE, policy.state)
    }

    @Test
    fun pinsConstantsAndSlotsVaryingArguments() {
        val policy = ReflexCompiler.compile(repeatedTraces(9))!!
        assertEquals("vault", policy.steps[0].constants["folder"])
        assertTrue("query" in policy.steps[0].slots)
        assertTrue("path" in policy.steps[1].slots)
        assertEquals("vault", policy.steps[2].constants["folder"])
        assertTrue(policy.steps[2].confirmRisk)
    }

    @Test
    fun heldOutValidationReportsAccuracy() {
        val policy = ReflexCompiler.compile(repeatedTraces(9))!!
        assertTrue(policy.heldOutTotal > 0)
        assertEquals(1.0, policy.heldOutAccuracy, 0.001)
    }

    @Test
    fun noReflexWithoutRepetition() {
        val events = trace("only", "x", "y", 0L)
        assertNull(ReflexCompiler.compile(events))
        assertTrue(ReflexCompiler.compileAll(events).isEmpty())
    }

    @Test
    fun rejectedStepsDoNotTeachTheReflex() {
        val events = repeatedTraces(2) +
            (2 until 6).flatMap { i ->
                trace("r$i", "topic$i", "Note $i", i * 100L, ReflexDecision.REJECTED)
            }
        assertNull(ReflexCompiler.compile(events))
    }

    @Test
    fun progressCountsRepeatsTowardFirstCandidate() {
        // Batch 6 empty state: 0/3 with no traces, then one repeat at a
        // time, full at MIN_SUPPORT; rejected steps never teach progress.
        assertEquals(0, ReflexCompiler.progress(emptyList()).repeated)
        assertEquals(1, ReflexCompiler.progress(repeatedTraces(1)).repeated)
        assertEquals(2, ReflexCompiler.progress(repeatedTraces(2)).repeated)
        val ready = ReflexCompiler.progress(repeatedTraces(ReflexCompiler.MIN_SUPPORT))
        assertEquals(ReflexCompiler.MIN_SUPPORT, ready.repeated)
        assertEquals(ReflexCompiler.MIN_SUPPORT, ready.required)
        assertTrue(ready.candidateReady)
        val rejected = (0 until 4).flatMap { i ->
            trace("r$i", "topic$i", "Note $i", i * 100L, ReflexDecision.REJECTED)
        }
        assertEquals(0, ReflexCompiler.progress(rejected).repeated)
        assertTrue(!ReflexCompiler.progress(repeatedTraces(2)).candidateReady)
    }

    @Test
    fun shadowPredictsNextStepAndFlagsExceptions() {
        val policy = ReflexCompiler.compile(repeatedTraces(9))!!
        val prefix = listOf(
            ReflexEvent("live", "fs_search", mapOf("query" to "new", "folder" to "vault"),
                ReflexDecision.APPROVED),
        )
        assertEquals("fs_read", ReflexCompiler.predictNext(policy, prefix)?.tool)

        val agreed = ReflexCompiler.shadowVerdict(
            policy, prefix,
            ReflexEvent("live", "fs_read", emptyMap(), ReflexDecision.APPROVED),
        )
        assertTrue(agreed.agreed)
        assertTrue(!agreed.exception)

        val exception = ReflexCompiler.shadowVerdict(
            policy,
            listOf(ReflexEvent("live", "weather", emptyMap(), ReflexDecision.APPROVED)),
            ReflexEvent("live", "fs_read", emptyMap(), ReflexDecision.APPROVED),
        )
        assertTrue(exception.exception)
        assertNull(exception.predictedTool)
    }

    @Test
    fun installRequiresUserAcceptanceAndEvidence() {
        val policy = ReflexCompiler.compile(repeatedTraces(9))!!
        try {
            ReflexCompiler.install(policy, userAccepted = false)
            fail("install without user acceptance must fail")
        } catch (expected: IllegalStateException) {
            // Approve/Reject is sacred: no silent installs.
        }
        val shadow = ReflexCompiler.startShadow(policy)
        assertEquals(ReflexState.SHADOW, shadow.state)
        val installed = ReflexCompiler.install(shadow, userAccepted = true)
        assertEquals(ReflexState.INSTALLED, installed.state)
        val rolledBack = ReflexCompiler.rollback(installed)
        assertEquals(ReflexState.ROLLED_BACK, rolledBack.state)
        assertTrue(rolledBack.version > installed.version)
    }

    @Test
    fun shadowStatsAccumulateOnlyOnVerdicts() {
        val policy = ReflexCompiler.compile(repeatedTraces(9))!!
        val prefix = listOf(
            ReflexEvent("live", "fs_search", mapOf("folder" to "vault"),
                ReflexDecision.APPROVED),
        )
        val agree = ReflexCompiler.shadowVerdict(
            policy, prefix, ReflexEvent("live", "fs_read", emptyMap(), ReflexDecision.APPROVED))
        val disagree = ReflexCompiler.shadowVerdict(
            policy, prefix, ReflexEvent("live", "weather", emptyMap(), ReflexDecision.APPROVED))
        val exception = ReflexCompiler.shadowVerdict(
            policy, emptyList(), ReflexEvent("live", "fs_read", emptyMap(), ReflexDecision.APPROVED))
        val updated = listOf(agree, disagree, exception)
            .fold(policy) { acc, verdict -> ReflexCompiler.recordShadow(acc, verdict) }
        assertEquals(1, updated.shadowAgreements)
        assertEquals(1, updated.shadowDisagreements)
        assertEquals(0.5, updated.shadowAccuracy!!, 0.001)
    }

    @Test
    fun serializationRoundTrips() {
        val policy = ReflexCompiler.compile(repeatedTraces(9), nowMs = 7L)!!
        val restored = ReflexCompiler.deserialize(ReflexCompiler.serialize(policy))
        assertEquals(policy, restored)
        assertNull(ReflexCompiler.deserialize("not json"))
    }

    @Test
    fun longTextArgumentsAreNeverPinnedAsConstants() {
        val longText = "x".repeat(ReflexCompiler.MAX_CONSTANT_CHARS + 1)
        val events = (0 until 6).flatMap { i ->
            listOf(
                ReflexEvent("s$i", "fs_read", mapOf("path" to "a.md"),
                    ReflexDecision.APPROVED, timestampMs = i * 10L),
                ReflexEvent("s$i", "note_create", mapOf("body" to longText),
                    ReflexDecision.APPROVED, confirmRisk = true, timestampMs = i * 10L + 1),
            )
        }
        val policy = ReflexCompiler.compile(events)!!
        assertTrue("body" in policy.steps[1].slots)
        assertTrue(policy.steps[1].constants.isEmpty())
    }
}
