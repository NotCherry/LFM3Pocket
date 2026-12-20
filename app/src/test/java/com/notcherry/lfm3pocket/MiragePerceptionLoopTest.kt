package com.notcherry.lfm3pocket

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiragePerceptionLoopTest {
    private class FakeDao : SceneLedgerDao {
        val rows = ArrayList<SceneObservation>()
        override fun insertObservation(value: SceneObservation) { rows.add(value) }
        override fun observations(id: String): List<SceneObservation> =
            rows.filter { it.conversationId == id }.sortedBy { it.seq }
        override fun recentLive(id: String, now: Long, limit: Int): List<SceneObservation> =
            rows.filter { it.conversationId == id && (it.pinned || it.expiresAt > now) }
                .sortedByDescending { it.seq }.take(limit)
        override fun lastSeq(id: String): Long? =
            rows.filter { it.conversationId == id }.maxOfOrNull { it.seq }
        override fun pruneExpired(id: String, now: Long): Int {
            val before = rows.size
            rows.removeAll { it.conversationId == id && !it.pinned && it.expiresAt <= now }
            return before - rows.size
        }
        override fun setPinned(id: String, pinned: Boolean, expiresAt: Long): Int = 0
    }

    private fun keyframe(hash: Long): MirageKeyframe {
        val metrics = FrameMetrics(128.0, 500.0, 0.1, 0.2, hash, 0.0, FrameHint.SCENE)
        return MirageKeyframe(
            FrameGateEvent(metrics, 0L, false, 3),
            RgbFrame(2, 2, ByteArray(12)),
            0,
            0L,
        )
    }

    private fun record(scene: String): MirageRecord = MirageRecord(
        scene = MirageScene(scene, ""),
        objects = listOf(MirageObject(id = 1, name = "desk", score = 0.9)),
        text = emptyList(),
        relations = emptyList(),
        form = null,
    )

    private fun loop(
        dao: FakeDao,
        describer: MirageDescriber,
        busy: () -> Boolean = { false },
        passes: MutableList<PerceptionPass> = ArrayList(),
    ): MiragePerceptionLoop = MiragePerceptionLoop(
        scope = CoroutineScope(Job()),
        describer = describer,
        repository = SceneLedgerRepository(dao),
        conversationId = "c1",
        sessionId = "s1",
        languageTag = { "pl" },
        isUserBusy = busy,
        thermalStatus = { "none" },
        onPass = { passes.add(it) },
        dispatcher = Dispatchers.Unconfined,
        clockMs = { 10_000L },
    )

    @Test
    fun keyframeDescribesAndInsertsWithInstrumentation() {
        val dao = FakeDao()
        val passes = ArrayList<PerceptionPass>()
        var seenLanguage = ""
        var seenOptions = ""
        val describer = MirageDescriber { _, _, _, options, language ->
            seenOptions = options
            seenLanguage = language
            MirageDescribeResult.Success(record("a desk"))
        }
        loop(dao, describer, passes = passes).submit(keyframe(123L))
        assertEquals(1, dao.rows.size)
        assertEquals("pl", seenLanguage)
        assertTrue(seenOptions.contains("\"scene\""))
        assertTrue(!seenOptions.contains("reasoning"))
        assertEquals(PerceptionOutcome.INSERTED, passes.single().outcome)
        assertEquals(1L, passes.single().observationSeq)
        assertTrue(passes.single().ledgerTokens > 0)
    }

    @Test
    fun userBusyCoalescesToNewestAndRunsOnLaneIdle() {
        val dao = FakeDao()
        val passes = ArrayList<PerceptionPass>()
        var busy = true
        var calls = 0
        val describer = MirageDescriber { _, _, _, _, _ ->
            calls++
            MirageDescribeResult.Success(record("scene $calls"))
        }
        val loop = loop(dao, describer, busy = { busy }, passes = passes)
        loop.submit(keyframe(111L))
        loop.submit(keyframe(222222L))
        assertEquals(0, calls)
        assertTrue(passes.any { it.outcome == PerceptionOutcome.SKIPPED_USER_BUSY })
        busy = false
        loop.onLaneIdle()
        assertEquals(1, calls)
        assertEquals(1, dao.rows.size)
        assertEquals(222222L, dao.rows.single().frameHash)
    }

    @Test
    fun unavailableBridgeWritesNothing() {
        val dao = FakeDao()
        val passes = ArrayList<PerceptionPass>()
        val describer = MirageDescriber { _, _, _, _, _ ->
            MirageDescribeResult.Unavailable("stub")
        }
        loop(dao, describer, passes = passes).submit(keyframe(999L))
        assertEquals(0, dao.rows.size)
        assertEquals(PerceptionOutcome.UNAVAILABLE, passes.single().outcome)
    }

    @Test
    fun cancellationDuringDescribeStopsLedgerWrite() {
        val dao = FakeDao()
        lateinit var loop: MiragePerceptionLoop
        val describer = MirageDescriber { _, _, _, _, _ ->
            loop.cancel()
            MirageDescribeResult.Success(record("a desk"))
        }
        loop = loop(dao, describer)
        loop.submit(keyframe(424242L))
        assertEquals(0, dao.rows.size)
    }
}
