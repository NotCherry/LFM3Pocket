package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #571 ledger pure logic: creation, pin rules, explicit closures. */
class RequestLedgerTest {
    @Test
    fun normalizeCollapsesWhitespaceAndCapsHugeMessages() {
        assertEquals("apple pie recipe", RequestLedger.normalize("  apple\n\n pie\t recipe "))
        val huge = RequestLedger.normalize("x".repeat(5000))
        assertEquals(RequestLedger.MAX_TEXT_CHARS, huge.length)
        assertTrue(huge.endsWith("…"))
        assertEquals("look [+1 photo]", RequestLedger.normalize("look", "[+1 photo]"))
    }

    @Test
    fun pinRulesEnglishAndPolishAreConservative() {
        for (text in listOf(
            "Remember: no cinnamon", "always reply briefly", "never use cinnamon",
            "From now on, metric units", "Zapamiętaj: bez cynamonu", "zawsze krótko",
            "nigdy nie dodawaj cynamonu", "Od teraz jednostki metryczne", "odtąd po polsku",
        )) {
            val entry = RequestLedger.entry(1, text)
            assertTrue(text, entry.pinned)
            assertEquals(text, RequestLedger.KIND_CONSTRAINT, entry.kind)
        }
        for (text in listOf("apple pie recipe", "przepis na szarlotkę", "whenever you can")) {
            val entry = RequestLedger.entry(1, text)
            assertFalse(text, entry.pinned)
            assertEquals(RequestLedger.KIND_REQUEST, entry.kind)
        }
    }

    @Test
    fun explicitClosingPhrasesOnlyCloseNamedPriorEntries() {
        val prior = listOf(
            RequestLedger.entry(1, "apple pie recipe"),
            RequestLedger.entry(2, "brownie recipe"),
        )
        assertEquals(
            mapOf(1L to RequestLedger.STATUS_DONE),
            RequestLedger.closureTargets(prior, "forget the apple pie"),
        )
        assertEquals(
            mapOf(2L to RequestLedger.STATUS_DONE),
            RequestLedger.closureTargets(prior, "anuluj brownie"),
        )
        assertEquals(
            mapOf(2L to RequestLedger.STATUS_DONE),
            RequestLedger.closureTargets(prior, "done with REQ-2"),
        )
        assertEquals(
            mapOf(1L to RequestLedger.STATUS_SUPERSEDED),
            RequestLedger.closureTargets(prior, "instead of apple pie, make a tart"),
        )
        // No closing phrase, or a phrase naming nothing known, closes nothing.
        assertTrue(RequestLedger.closureTargets(prior, "apple pie recipe please").isEmpty())
        assertTrue(RequestLedger.closureTargets(prior, "forget the weather").isEmpty())
        val closed = RequestLedger.applyClosures(prior, "forget the apple pie")
        assertEquals(RequestLedger.STATUS_DONE, closed[0].status)
        assertEquals(RequestLedger.STATUS_OPEN, closed[1].status)
    }

}
