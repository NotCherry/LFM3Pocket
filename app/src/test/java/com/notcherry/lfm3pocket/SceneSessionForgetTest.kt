package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneSessionForgetTest {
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

    private fun observation(
        seq: Long,
        conversationId: String = "c1",
        sessionId: String = "s1",
        pinned: Boolean = false,
        expiresAt: Long = 10_000L,
    ): SceneObservation = SceneObservation(
        id = "$conversationId/OBS-$seq",
        conversationId = conversationId,
        sessionId = sessionId,
        seq = seq,
        createdAt = 0L,
        kind = "SCENE",
        summary = "summary $seq",
        extractedTextJson = "[]",
        confidence = 0.5,
        frameHash = seq,
        frameRef = if (pinned) "frame-$seq" else null,
        pinned = pinned,
        expiresAt = expiresAt,
    )

    private fun seededDao(): FakeDao = FakeDao().apply {
        rows.addAll(
            listOf(
                observation(1),
                observation(2, pinned = true),
                observation(3, sessionId = "s2"),
                observation(4, conversationId = "c2"),
            ),
        )
    }

    @Test
    fun discardSessionKeepsPinnedAndOtherSessions() {
        val dao = seededDao()
        val repo = SceneLedgerRepository(dao)
        assertEquals(1, repo.discardSession("c1", "s1"))
        assertEquals(listOf(2L, 3L, 4L), dao.rows.map { it.seq }.sorted())
    }

    @Test
    fun forgetSessionWithPinnedDeletesPinnedToo() {
        val dao = seededDao()
        val repo = SceneLedgerRepository(dao)
        assertEquals(2, repo.forgetSession("c1", "s1", includePinned = true))
        assertEquals(listOf(3L, 4L), dao.rows.map { it.seq }.sorted())
    }

    @Test
    fun forgetConversationDefaultsToKeepingPinned() {
        val dao = seededDao()
        val repo = SceneLedgerRepository(dao)
        assertEquals(2, repo.forgetConversation("c1"))
        assertEquals(listOf(2L, 4L), dao.rows.map { it.seq }.sorted())
        assertEquals(1, repo.forgetConversation("c1", includePinned = true))
        assertEquals(listOf(4L), dao.rows.map { it.seq })
    }

    @Test
    fun forgetObservationDeletesEvenPinned() {
        val dao = seededDao()
        val repo = SceneLedgerRepository(dao)
        assertEquals(1, repo.forgetObservation("c1/OBS-2"))
        assertTrue(dao.rows.none { it.seq == 2L })
        assertEquals(0, repo.forgetObservation("c1/OBS-2"))
    }

    @Test
    fun blankIdsDeleteNothing() {
        val dao = seededDao()
        val repo = SceneLedgerRepository(dao)
        assertEquals(0, repo.discardSession("", "s1"))
        assertEquals(0, repo.discardSession("c1", " "))
        assertEquals(0, repo.forgetConversation(""))
        assertEquals(0, repo.forgetObservation(""))
        assertEquals(4, dao.rows.size)
    }

    @Test
    fun planPreviewsDeleteAndKeptPinned() {
        val rows = seededDao().rows
        val plan = SceneSessionForget.plan(
            rows,
            SceneSessionForget.Scope.Session("c1", "s1"),
        )
        assertEquals(listOf("c1/OBS-1"), plan.deleteIds)
        assertEquals(listOf("c1/OBS-2"), plan.keptPinnedIds)

        val forgetAll = SceneSessionForget.plan(
            rows,
            SceneSessionForget.Scope.Conversation("c1"),
            includePinned = true,
        )
        assertEquals(listOf("c1/OBS-1", "c1/OBS-2", "c1/OBS-3"), forgetAll.deleteIds)
        assertTrue(forgetAll.keptPinnedIds.isEmpty())
    }

    @Test
    fun planExpiredScopeNeverTouchesPinned() {
        val rows = listOf(
            observation(1, expiresAt = 500L),
            observation(2, pinned = true, expiresAt = 500L),
            observation(3, expiresAt = 5_000L),
        )
        val plan = SceneSessionForget.plan(
            rows,
            SceneSessionForget.Scope.Expired("c1", nowMs = 1_000L),
            includePinned = true,
        )
        assertEquals(listOf("c1/OBS-1"), plan.deleteIds)
    }

    @Test
    fun planBlankScopeMatchesNothing() {
        val plan = SceneSessionForget.plan(
            seededDao().rows,
            SceneSessionForget.Scope.Session("", ""),
            includePinned = true,
        )
        assertTrue(plan.deleteIds.isEmpty())
    }
}
