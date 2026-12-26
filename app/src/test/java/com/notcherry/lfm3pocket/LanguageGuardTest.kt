package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Explicit reply-language guard: confident mismatch detection. */
class LanguageGuardTest {
    @Test
    fun detectsSwitchToEnglishInEveryGateLanguage() {
        assertTrue(
            LanguageGuard.isMismatch(
                "I don't have access to the current time, so I can't tell you.",
                "es",
            ),
        )
        assertTrue(LanguageGuard.isMismatch("It's currently 10:30 AM.", "pt-BR"))
        assertTrue(
            LanguageGuard.isMismatch(
                "I don't have access to the current time. Please check your device.",
                "de",
            ),
        )
        assertTrue(LanguageGuard.isMismatch("The time is 2:15 PM.", "hi"))
    }

    @Test
    fun correctLanguageAndNeutralAnswersAreNotMismatches() {
        assertFalse(
            LanguageGuard.isMismatch("No tengo acceso a la hora actual.", "es"),
        )
        assertFalse(
            LanguageGuard.isMismatch("Atualmente, são 10:30 da manhã.", "pt-BR"),
        )
        assertFalse(
            LanguageGuard.isMismatch(
                "Ich habe keine Informationen über die aktuelle Zeit.",
                "de",
            ),
        )
        assertFalse(LanguageGuard.isMismatch("42, 275, 1.500, 1.000.000", "de"))
        assertFalse(LanguageGuard.isMismatch("", "es"))
        assertFalse(LanguageGuard.isMismatch("I don't have access.", null))
    }

    @Test
    fun detectMirrorsGateHeuristicOnShortAnswers() {
        assertEquals(
            "pt-br",
            LanguageGuard.detect(
                "Converter 5 milhas para quilômetros. Resumo: 8,0467 km.",
            ),
        )
        assertEquals(
            "es",
            LanguageGuard.detect(
                "No puedo acceder a tu vault ni a tus notas, ya que no tengo acceso.",
            ),
        )
    }

    @Test
    fun polishRepliesWithCodeBlocksAndDiacriticsAreNotMismatches() {
        val withCode = """
            Oto przykład:
            ```python
            import asyncio
            def check(items):
                for x in items:
                    if not x:
                        return False
                return True
            ```
        """.trimIndent()
        assertFalse(LanguageGuard.isMismatch(withCode, "pl"))
        assertFalse(
            LanguageGuard.isMismatch(
                "Potwierdzam: Alpha → Otter, Beta → Cedar",
                "pl",
            ),
        )
        assertTrue(
            LanguageGuard.isMismatch(
                "I do not have access to the current time right now.",
                "pl",
            ),
        )
    }
}
