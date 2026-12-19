package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Batch 4 History: previews never carry model syntax, and the list
 * groups by local calendar day (docs/design-standards.md, History).
 */
class HistoryPreviewTest {
    @Test
    fun citeLineNeverReachesPreview() {
        val raw = "The train costs 189 zł.\n" +
            "[cite: notes/trip.md#Budget] \"The train to Gdańsk costs 189 zł\""
        val preview = cleanHistoryPreviewText("assistant", raw)
        assertEquals("The train costs 189 zł.", preview)
        assertFalse(preview.contains("[cite:"))
    }

    @Test
    fun citeOnlyAnswerPreviewsAsQuote() {
        val raw = "[cite: note.md2] \"Flights are reimbursed in full\""
        assertEquals(
            "Flights are reimbursed in full",
            cleanHistoryPreviewText("assistant", raw),
        )
    }

    @Test
    fun inlineCiteLabelAndMarkdownAreStripped() {
        val raw = "## Summary\nSee [the note](https://example.com) [cite: a.md] **now**"
        assertEquals(
            "Summary See the note now",
            cleanHistoryPreviewText("assistant", raw),
        )
    }

    @Test
    fun interruptedToolCallMarkupNeverReachesPreview() {
        // Issue #565: legacy row checkpointed mid-tool-call, unclosed block.
        val raw = "<tool_call>\n<function=set_timer>\n<parameter=seconds>\n300\n" +
            "</parameter>\n<parameter=label>\n5 minutes\n</parameter>\n"
        assertEquals("", cleanHistoryPreviewText("assistant", raw))
    }

    @Test
    fun proseBeforeToolCallPreviewsWithoutMarkup() {
        val raw = "Timer set.\n<tool_call><function=set_timer>" +
            "<parameter=seconds>300</parameter></function></tool_call>"
        assertEquals("Timer set.", cleanHistoryPreviewText("assistant", raw))
    }

    @Test
    fun userTextKeepsWordsDropsMarkdown() {
        assertEquals(
            "Plan for Monday",
            cleanHistoryPreviewText("user", "# Plan for **Monday**"),
        )
    }

    @Test
    fun groupsByCalendarDayNot24Hours() {
        val zone = TimeZone.getTimeZone("Europe/Warsaw")
        fun at(dayOffset: Int, hour: Int, minute: Int): Long {
            val cal = Calendar.getInstance(zone)
            cal.set(2026, Calendar.DECEMBER, 19, hour, minute, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.add(Calendar.DAY_OF_YEAR, dayOffset)
            return cal.timeInMillis
        }
        val now = at(0, 0, 1)
        assertEquals(HistoryGroup.TODAY, historyGroup(at(0, 0, 0), now, zone))
        assertEquals(HistoryGroup.YESTERDAY, historyGroup(at(-1, 23, 59), now, zone))
        assertEquals(HistoryGroup.YESTERDAY, historyGroup(at(-1, 0, 0), now, zone))
        assertEquals(HistoryGroup.EARLIER, historyGroup(at(-2, 23, 59), now, zone))
        // Clock skew into the future still shows under Today.
        assertEquals(HistoryGroup.TODAY, historyGroup(at(1, 12, 0), now, zone))
    }
}
