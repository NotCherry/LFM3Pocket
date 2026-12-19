package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch 5: settings search matches without diacritics or case. */
class SettingsSearchNormalizeTest {
    @Test
    fun polishDiacriticsAreFolded() {
        assertEquals("jezyk", SettingsSearchController.normalize("JĘZYK"))
        assertEquals("zrodlo", SettingsSearchController.normalize("  Źródło "))
        assertEquals("lodz", SettingsSearchController.normalize("Łódź"))
    }

    @Test
    fun queryMatchesHeadingText() {
        val heading = SettingsSearchController.normalize("WEB SEARCH")
        assertTrue(heading.contains(SettingsSearchController.normalize("search")))
        assertTrue(
            SettingsSearchController.normalize("Wyszukiwanie w sieci")
                .contains(SettingsSearchController.normalize("sieci")),
        )
    }

    @Test
    fun indexTitlesAreSentenceCase() {
        assertEquals("Web search", SettingsSearchController.titleCase("WEB SEARCH"))
        assertEquals("Model", SettingsSearchController.titleCase("MODEL"))
    }
}
