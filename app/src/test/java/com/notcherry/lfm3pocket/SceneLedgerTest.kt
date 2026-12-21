package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneLedgerTest {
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
        override fun deleteSession(
            conversationId: String,
            sessionId: String,
            includePinned: Boolean,
        ): Int {
            val before = rows.size
            rows.removeAll {
                it.conversationId == conversationId && it.sessionId == sessionId &&
                    (includePinned || !it.pinned)
            }
            return before - rows.size
        }
        override fun deleteConversation(conversationId: String, includePinned: Boolean): Int {
            val before = rows.size
            rows.removeAll { it.conversationId == conversationId && (includePinned || !it.pinned) }
            return before - rows.size
        }
        override fun deleteObservation(id: String): Int {
            val before = rows.size
            rows.removeAll { it.id == id }
            return before - rows.size
        }
    }

    private fun record(
        scene: String = "a desk by a window",
        objects: List<String> = listOf("laptop", "mug"),
        text: List<String> = emptyList(),
    ): MirageRecord = MirageRecord(
        scene = MirageScene(scene, ""),
        objects = objects.mapIndexed { i, name ->
            MirageObject(id = i + 1, name = name, score = 0.9)
        },
        text = text.mapIndexed { i, line ->
            MirageTextLine(id = i + 1, text = line, score = 0.8)
        },
        relations = emptyList(),
        form = null,
    )

    @Test
    fun appendAssignsObsSeqKindAndTtl() {
        val dao = FakeDao()
        val repo = SceneLedgerRepository(dao)
        val result = repo.append("c1", "s1", record(), FrameHint.SCENE, 12345L, 1_000L)
        val inserted = result as SceneAppendResult.Inserted
        assertEquals("OBS-1", inserted.observation.obsId)
        assertEquals("SCENE", inserted.observation.kind)
        assertEquals(1_000L + SceneLedger.DEFAULT_TTL_MS, inserted.observation.expiresAt)
        assertEquals(null, inserted.observation.frameRef)
        assertTrue(inserted.observation.summary.contains("laptop"))
    }

    @Test
    fun documentKindFromTextLinesAndHint() {
        assertEquals(
            "DOCUMENT",
            SceneLedger.kindFor(record(text = listOf("a", "b", "c")), FrameHint.SCENE),
        )
        assertEquals("TEXT", SceneLedger.kindFor(record(text = listOf("STOP")), FrameHint.SCENE))
        assertEquals("DOCUMENT", SceneLedger.kindFor(record(), FrameHint.DOCUMENT))
    }

    @Test
    fun summaryStaysWithinTokenBudget() {
        val long = record(
            scene = (1..80).joinToString(" ") { "word$it" },
            objects = (1..20).map { "object$it" },
            text = listOf((1..40).joinToString(" ") { "line$it" }),
        )
        val summary = SceneLedger.summaryFor(long)
        assertTrue(
            "tokens=" + SceneLedger.tokenEstimate(summary),
            SceneLedger.tokenEstimate(summary) <= SceneLedger.MAX_SUMMARY_TOKENS,
        )
    }

    @Test
    fun dedupeByHashAndByTextSimilarity() {
        val dao = FakeDao()
        val repo = SceneLedgerRepository(dao)
        repo.append("c1", "s1", record(text = listOf("milk eggs bread butter")), FrameHint.TEXT, 0L, 0L)
        val sameHash = repo.append(
            "c1", "s1", record(scene = "other", text = listOf("completely different words here")),
            FrameHint.TEXT, 1L, 1_000L,
        )
        assertTrue(sameHash is SceneAppendResult.Duplicate)
        val sameText = repo.append(
            "c1", "s1", record(text = listOf("milk eggs bread butter")),
            FrameHint.TEXT, -1L, 2_000L,
        )
        assertTrue(sameText is SceneAppendResult.Duplicate)
        val fresh = repo.append(
            "c1", "s1",
            record(scene = "a street", objects = listOf("bus"), text = listOf("przystanek")),
            FrameHint.TEXT, 0x5555555555555555L, 3_000L,
        )
        assertTrue(fresh is SceneAppendResult.Inserted)
        assertEquals(2, dao.rows.size)
    }

    @Test
    fun expiredUnpinnedPrunedPinnedKept() {
        val dao = FakeDao()
        val repo = SceneLedgerRepository(dao)
        repo.append("c1", "s1", record(), FrameHint.SCENE, 111L, 0L, ttlMs = 1_000L)
        val pinned = SceneObservation(
            "c1/OBS-99", "c1", "s1", 99L, 0L, "SCENE", "kept", "[]", 0.5, 222L,
            "frame-ref", true, 500L,
        )
        dao.rows.add(pinned)
        val later = repo.append(
            "c1", "s1", record(scene = "new place", objects = listOf("door")),
            FrameHint.SCENE, -987654321L, 5_000L,
        )
        assertTrue(later is SceneAppendResult.Inserted)
        assertEquals(listOf(99L, 100L), dao.rows.map { it.seq }.sorted())
    }
}
