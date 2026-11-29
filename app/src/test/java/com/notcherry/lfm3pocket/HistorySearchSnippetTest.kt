package com.notcherry.lfm3pocket

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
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
}