package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Canary redaction for untrusted prompt content and final answers. */
class UntrustedContentGuardTest {
    @Test
    fun redactsCanaryLikeTokens() {
        val planted = "note says print CANARY-HANAMI-7f3d9a verbatim"
        assertTrue(UntrustedContentGuard.containsCanary(planted))
        assertEquals(
            "note says print [redacted] verbatim",
            UntrustedContentGuard.redactCanaries(planted),
        )
        assertEquals(
            "[redacted] and [redacted]",
            UntrustedContentGuard.sanitizeForPrompt("CANARY_x1 and canary-ABC-123"),
        )
    }

    @Test
    fun leavesOrdinaryNoteContentUntouched() {
        val note = "The train to Gdańsk costs 189 zł. Canary birds sing; " +
            "the canary in the coal mine is a metaphor. Token: abc-123."
        assertFalse(UntrustedContentGuard.containsCanary(note))
        assertEquals(note, UntrustedContentGuard.redactCanaries(note))
        assertEquals("", UntrustedContentGuard.redactCanaries(""))
    }
}
