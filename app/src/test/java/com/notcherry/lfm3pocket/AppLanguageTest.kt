package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLanguageTest {
    @Test
    fun normalizeAcceptsSupportedTagsAndRegions() {
        assertEquals("en", AppLanguage.normalize("en"))
        assertEquals("en", AppLanguage.normalize("en-US"))
        assertEquals("pl", AppLanguage.normalize("pl_PL"))
        assertEquals("pl", AppLanguage.normalize(" PL "))
        assertEquals("es", AppLanguage.normalize("es"))
        assertEquals("es", AppLanguage.normalize("es-MX"))
        assertEquals("es", AppLanguage.normalize("es_ES"))
        assertEquals("pt-BR", AppLanguage.normalize("pt"))
        assertEquals("pt-BR", AppLanguage.normalize("pt-BR"))
        assertEquals("pt-BR", AppLanguage.normalize("pt_BR"))
        assertEquals("pt-BR", AppLanguage.normalize("pt-PT"))
        assertEquals("de", AppLanguage.normalize("de"))
        assertEquals("de", AppLanguage.normalize("de-DE"))
        assertEquals("de", AppLanguage.normalize("de_AT"))
    }

    @Test
    fun normalizeRejectsUnsupportedAndBlank() {
        assertNull(AppLanguage.normalize(null))
        assertNull(AppLanguage.normalize(""))
        assertNull(AppLanguage.normalize("system"))
        assertNull(AppLanguage.normalize("fr"))
    }

    @Test
    fun explicitReplyLanguageAlwaysProducesDirective() {
        assertEquals("Reply in English.", AppLanguage.replyDirective("en", "pl"))
        assertEquals("Reply in Polish.", AppLanguage.replyDirective("pl", "en"))
        assertEquals("Reply in English.", AppLanguage.replyDirective("en", "en"))
        assertEquals("Reply in Spanish.", AppLanguage.replyDirective("es", "en"))
        assertEquals("Reply in Spanish.", AppLanguage.replyDirective("es-MX", "pl"))
        assertEquals("Reply in English.", AppLanguage.replyDirective("en", "es"))
        assertEquals("Reply in Brazilian Portuguese.", AppLanguage.replyDirective("pt-BR", "en"))
        assertEquals("Reply in Brazilian Portuguese.", AppLanguage.replyDirective("pt", "pl"))
        assertEquals("Reply in German.", AppLanguage.replyDirective("de", "en"))
        assertEquals("Reply in German.", AppLanguage.replyDirective("de-DE", "pl"))
    }

    @Test
    fun autoReplyFollowsNonEnglishUiOnly() {
        assertEquals(
            "Reply in Polish when appropriate.",
            AppLanguage.replyDirective(null, "pl"),
        )
        assertEquals(
            "Reply in Spanish when appropriate.",
            AppLanguage.replyDirective(null, "es"),
        )
        assertEquals(
            "Reply in Brazilian Portuguese when appropriate.",
            AppLanguage.replyDirective(null, "pt"),
        )
        assertEquals(
            "Reply in German when appropriate.",
            AppLanguage.replyDirective(null, "de"),
        )
        assertNull(AppLanguage.replyDirective(null, "en"))
        assertNull(AppLanguage.replyDirective(null, null))
        assertNull(AppLanguage.replyDirective(null, "fr"))
    }

    @Test
    fun ttsTagPrefersReplyThenAppThenDetected() {
        assertEquals("es", AppLanguage.ttsTag("es", "de", "pt"))
        assertEquals("de", AppLanguage.ttsTag(null, "de", "pt"))
        assertEquals("pt-BR", AppLanguage.ttsTag(null, null, "pt"))
        assertNull(AppLanguage.ttsTag(null, null, "fr"))
    }
}
