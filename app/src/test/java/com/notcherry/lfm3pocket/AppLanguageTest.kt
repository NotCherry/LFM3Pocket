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
    }

    @Test
    fun normalizeRejectsUnsupportedAndBlank() {
        assertNull(AppLanguage.normalize(null))
        assertNull(AppLanguage.normalize(""))
        assertNull(AppLanguage.normalize("system"))
        assertNull(AppLanguage.normalize("de"))
    }

    @Test
    fun explicitReplyLanguageAlwaysProducesDirective() {
        assertEquals("Reply in English.", AppLanguage.replyDirective("en", "pl"))
        assertEquals("Reply in Polish.", AppLanguage.replyDirective("pl", "en"))
        assertEquals("Reply in English.", AppLanguage.replyDirective("en", "en"))
    }

    @Test
    fun autoReplyFollowsNonEnglishUiOnly() {
        assertEquals(
            "Reply in Polish when appropriate.",
            AppLanguage.replyDirective(null, "pl"),
        )
        assertNull(AppLanguage.replyDirective(null, "en"))
        assertNull(AppLanguage.replyDirective(null, null))
        assertNull(AppLanguage.replyDirective(null, "de"))
    }
}
