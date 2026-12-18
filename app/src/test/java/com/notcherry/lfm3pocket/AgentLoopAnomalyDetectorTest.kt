package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AgentLoopAnomalyDetectorTest {
    @Test
    fun healthySequenceDoesNotFire() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("search_tools", true))
        assertNull(detector.record("fs_read", true))
        assertNull(detector.record("fs_search", true))
        assertNull(detector.record("web_search", true))
    }

    @Test
    fun periodTwoCycleFires() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("fs_read", true))
        assertNull(detector.record("fs_search", true))
        assertNull(detector.record("fs_read", true))
        val verdict = detector.record("fs_search", true)
        assertNotNull(verdict)
        assertEquals(AgentLoopAnomalyDetector.Kind.CYCLE, verdict?.kind)
    }

    @Test
    fun periodThreeCycleFires() {
        val detector = AgentLoopAnomalyDetector()
        listOf("a", "b", "c", "a", "b").forEach { assertNull(detector.record(it, true)) }
        assertEquals(AgentLoopAnomalyDetector.Kind.CYCLE, detector.record("c", true)?.kind)
    }

    @Test
    fun sameToolThreeTimesFires() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("web_search", true))
        assertNull(detector.record("web_search", true))
        assertEquals(AgentLoopAnomalyDetector.Kind.CYCLE, detector.record("web_search", true)?.kind)
    }

    @Test
    fun sameToolDifferentArgumentsIsProgress() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("fs_read", true, "fs_read:a.md"))
        assertNull(detector.record("fs_read", true, "fs_read:b.md"))
        assertNull(detector.record("fs_read", true, "fs_read:c.md"))
        assertNull(detector.record("fs_read", true, "fs_read:d.md"))
    }

    @Test
    fun threeConsecutiveErrorsFireAndSuccessResets() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("fs_read", false))
        assertNull(detector.record("fs_search", false))
        assertNull(detector.record("fs_read", true))
        assertNull(detector.record("web_search", false))
        assertNull(detector.record("weather", false))
        assertEquals(
            AgentLoopAnomalyDetector.Kind.REPEATED_ERROR,
            detector.record("calendar", false)?.kind,
        )
    }

    @Test
    fun searchLoopFires() {
        val detector = AgentLoopAnomalyDetector()
        assertNull(detector.record("search_tools", true))
        assertNull(detector.record("search_tools", true))
        assertEquals(
            AgentLoopAnomalyDetector.Kind.SEARCH_LOOP,
            detector.record("search_tools", true)?.kind,
        )
    }

    @Test
    fun firesOnlyOnce() {
        val detector = AgentLoopAnomalyDetector()
        repeat(2) { detector.record("search_tools", true) }
        assertNotNull(detector.record("search_tools", true))
        assertNull(detector.record("search_tools", true))
        assertNull(detector.record("fs_read", false))
    }
}
