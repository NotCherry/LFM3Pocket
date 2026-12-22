package com.notcherry.lfm3pocket

import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeSafetyPerfTest {
    private fun notice(
        text: String = "12 tok/s",
        microphoneCapture: Boolean = false,
        vararg actions: RuntimeNotice.Action =
            arrayOf(RuntimeNotice.Action.STOP, RuntimeNotice.Action.OPEN),
    ): RuntimeNotice = RuntimeNotice.of(
        RuntimeNotice.Kind.GENERATING,
        "Hanami",
        text,
        false,
        0,
        0,
        "",
        false,
        microphoneCapture,
        *actions,
    )

    @Test
    fun sameRenderedNoticeComparesAllRenderedFields() {
        val base = notice()
        assertTrue(ModelRuntime.sameRenderedNotice(base, base))
        assertTrue(ModelRuntime.sameRenderedNotice(null, null))
        assertFalse(ModelRuntime.sameRenderedNotice(base, null))
        assertTrue(ModelRuntime.sameRenderedNotice(base, notice()))
        assertFalse(ModelRuntime.sameRenderedNotice(base, notice(text = "14 tok/s")))
        assertFalse(ModelRuntime.sameRenderedNotice(base, notice(microphoneCapture = true)))
        assertFalse(
            ModelRuntime.sameRenderedNotice(base, notice(actions = arrayOf(RuntimeNotice.Action.STOP))),
        )
    }

    @Test
    fun localDiagnosticsCapsEventsAtMaxAndDropsOldest() {
        val clock = AtomicLong(1L)
        val diagnostics = LocalDiagnostics { clock.getAndIncrement() }
        val total = LocalDiagnostics.MAX_EVENTS + 25
        for (i in 0 until total) {
            diagnostics.record(LocalDiagnostics.Kind.MEMORY, i.toLong(), "event=$i")
        }
        val snapshot = diagnostics.snapshot()
        assertEquals(LocalDiagnostics.MAX_EVENTS, snapshot.size)
        assertEquals("event=25", snapshot.first().detail)
        assertEquals("event=${total - 1}", snapshot.last().detail)
    }
}
