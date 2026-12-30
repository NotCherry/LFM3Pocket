package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings list search matches without diacritics or case. */
class SettingsNavigationNormalizeTest {
    @Test
    fun polishDiacriticsAreFolded() {
        assertEquals("jezyk", SettingsNavigationController.normalize("JĘZYK"))
        assertEquals("zrodlo", SettingsNavigationController.normalize("  Źródło "))
        assertEquals("lodz", SettingsNavigationController.normalize("Łódź"))
    }

    @Test
    fun queryMatchesHeadingText() {
        val heading = SettingsNavigationController.normalize("WEB SEARCH")
        assertTrue(heading.contains(SettingsNavigationController.normalize("search")))
        assertTrue(
            SettingsNavigationController.normalize("Wyszukiwanie w sieci")
                .contains(SettingsNavigationController.normalize("sieci")),
        )
    }

    @Test
    fun indexTitlesAreSentenceCase() {
        assertEquals("Web search", SettingsNavigationController.titleCase("WEB SEARCH"))
        assertEquals("Model", SettingsNavigationController.titleCase("MODEL"))
        assertEquals("External tools & MCP", SettingsNavigationController.titleCase("EXTERNAL TOOLS & MCP"))
        assertEquals(
            "Zewnętrzne narzędzia i MCP",
            SettingsNavigationController.titleCase("ZEWNĘTRZNE NARZĘDZIA I MCP"),
        )
    }
}
