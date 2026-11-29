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

    @Test fun internalQuotesAreEscaped() {
        assertEquals("\"say\"* \"hi\"*", HistoryFtsQuery.toMatchExpression("say \"hi\""))
        assertEquals("\"nested\"* \"quote\"*", HistoryFtsQuery.toMatchExpression("""nested "quote""""))
    }

    @Test fun unicodeTermsArePreserved() {
        assertEquals("\"Zażółć\"*", HistoryFtsQuery.toMatchExpression("Zażółć"))
    }
}