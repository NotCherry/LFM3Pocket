package com.notcherry.lfm3pocket

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistorySearchSnippetTest {
    @Test fun highlightsMarkedRegions() {
        val start = HistoryFtsQuery.SNIPPET_HIGHLIGHT_START
        val end = HistoryFtsQuery.SNIPPET_HIGHLIGHT_END
        val annotated = historySearchSnippetAnnotated(
            "before ${start}hit$end after",
            SpanStyle(),
            SpanStyle(fontWeight = FontWeight.Bold),
        )
        assertEquals("before hit after", annotated.text)
        assertTrue(
            annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold },
        )
    }

    @Test fun toolCallMarkupNeverReachesSnippet() {
        // Issue #565: a legacy row checkpointed mid-tool-call must not
        // surface raw protocol markup through search either.
        val annotated = historySearchSnippetAnnotated(
            "Timer set. <tool_call><function=set_timer>" +
                "<parameter=seconds>300</parameter>",
            SpanStyle(),
            SpanStyle(fontWeight = FontWeight.Bold),
        )
        assertFalse(annotated.text.contains("tool_call"))
        assertFalse(annotated.text.contains("set_timer"))
        assertTrue(annotated.text.contains("Timer set."))
    }
}