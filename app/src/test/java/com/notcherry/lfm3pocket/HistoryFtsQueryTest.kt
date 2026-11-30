package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryFtsQueryTest {
    @Test fun blankInputReturnsNull() {
        assertNull(HistoryFtsQuery.toMatchExpression(null))
        assertNull(HistoryFtsQuery.toMatchExpression(""))
        assertNull(HistoryFtsQuery.toMatchExpression("   "))
        assertNull(HistoryFtsQuery.toMatchExpression("""():"*"""))
    }

    @Test fun prefixTermsAreQuotedAndJoined() {
        assertEquals("\"hello\"*", HistoryFtsQuery.toMatchExpression("hello"))
        assertEquals("\"foo\"* \"bar\"*", HistoryFtsQuery.toMatchExpression("foo   bar"))
    }

    @Test fun punctuationSplitsIntoSeparateTerms() {
        assertEquals("\"e\"* \"mail\"*", HistoryFtsQuery.toMatchExpression("e-mail"))
        assertEquals("\"can\"* \"t\"*", HistoryFtsQuery.toMatchExpression("can't"))
        assertEquals("\"say\"* \"hi\"*", HistoryFtsQuery.toMatchExpression("say \"hi\""))
    }

    @Test fun unicodeTermsArePreserved() {
        assertEquals("\"Zażółć\"*", HistoryFtsQuery.toMatchExpression("Zażółć"))
        assertEquals("\"zazolc\"*", HistoryFtsQuery.toMatchExpression("zazolc"))
    }

    @Test fun polishStrokeFallbackCoversAsciiLQueries() {
        assertEquals(listOf("\"zazołc\"*"), HistoryFtsQuery.toStrokeFallbackExpressions("zazolc"))
        assertEquals(listOf("\"łodz\"*"), HistoryFtsQuery.toStrokeFallbackExpressions("lodz"))
        assertEquals(emptyList<String>(), HistoryFtsQuery.toStrokeFallbackExpressions("Warsaw"))
    }
}