package com.notcherry.lfm3pocket

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatSessionStateTest {
    @Test
    fun initialSnapshotIsCurrentValue() = runTest {
        val initial = ChatSnapshot(emptyList(), "ready", false)
        val state = ChatSessionState(initial)
        assertSame(initial, state.snapshots.value)
        assertSame(initial, state.snapshots.first())
    }

    @Test
    fun publishReplacesCurrentValue() = runTest {
        val state = ChatSessionState(ChatSnapshot(emptyList(), "", false))
        val next = ChatSnapshot(emptyList(), "generating", true)
        state.publish(next)
        assertSame(next, state.snapshots.value)
        assertEquals("generating", state.snapshots.first().status)
        assertEquals(true, state.snapshots.first().generating)
    }
}
