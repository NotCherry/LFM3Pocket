package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * Characterization tests for the pure text helpers extracted from ModelRuntime
 * into [ModelRuntimeText] (Kotlin-first batch 59). Expectations pin the
 * original Java behaviour, including Java trim and regex `\s` edge semantics.
 */
class ModelRuntimeTextTest {
    // unloadStatusFor

    @Test
    fun unloadStatusThermalPrefix() {
        assertEquals(
            "Model unloaded due to severe device heat. Reload it in Settings once cooled.",
            ModelRuntimeText.unloadStatusFor("policy-thermal"),
        )
        assertEquals(
            "Model unloaded due to severe device heat. Reload it in Settings once cooled.",
            ModelRuntimeText.unloadStatusFor("policy-thermal-severe"),
        )
    }

    @Test
    fun unloadStatusMemoryPrefix() {
        assertEquals(
            "Model unloaded due to critical memory pressure. Reload it in Settings to continue.",
            ModelRuntimeText.unloadStatusFor("policy-memory"),
        )
        assertEquals(
            "Model unloaded due to critical memory pressure. Reload it in Settings to continue.",
            ModelRuntimeText.unloadStatusFor("policy-memory-critical"),
        )
    }

    @Test
    fun unloadStatusIdlePrefix() {
        assertEquals(
            "Model unloaded after idle timeout. Reload it in Settings to continue.",
            ModelRuntimeText.unloadStatusFor("policy-idle"),
        )
        assertEquals(
            "Model unloaded after idle timeout. Reload it in Settings to continue.",
            ModelRuntimeText.unloadStatusFor("policy-idle-30m"),
        )
    }

    @Test
    fun unloadStatusPolicyExactMatchesOnly() {
        val expected = "Model unloaded due to memory or thermal pressure. Reload it in Settings to continue."
        assertEquals(expected, ModelRuntimeText.unloadStatusFor("policy-cancel"))
        assertEquals(expected, ModelRuntimeText.unloadStatusFor("policy"))
        // Prefixes that are not exact matches fall through to the default.
        assertEquals(
            "Model unloaded. Selected files remain available for reload.",
            ModelRuntimeText.unloadStatusFor("policy-cancelled"),
        )
        assertEquals(
            "Model unloaded. Selected files remain available for reload.",
            ModelRuntimeText.unloadStatusFor("policy-"),
        )
    }

    @Test
    fun unloadStatusFgsTimeoutExactOnly() {
        assertEquals(
            "Background session timed out; model unloaded. Reload it in Settings to continue.",
            ModelRuntimeText.unloadStatusFor("fgs-timeout"),
        )
        assertEquals(
            "Model unloaded. Selected files remain available for reload.",
            ModelRuntimeText.unloadStatusFor("fgs-timeout-x"),
        )
    }

    @Test
    fun unloadStatusDefaultForNullEmptyAndUnknown() {
        val expected = "Model unloaded. Selected files remain available for reload."
        assertEquals(expected, ModelRuntimeText.unloadStatusFor(null))
        assertEquals(expected, ModelRuntimeText.unloadStatusFor(""))
        assertEquals(expected, ModelRuntimeText.unloadStatusFor("chat-closed"))
        assertEquals(expected, ModelRuntimeText.unloadStatusFor("POLICY-THERMAL"))
        assertEquals(expected, ModelRuntimeText.unloadStatusFor(" policy-thermal"))
    }

    // localeForSpokenText

    @Test
    fun localePolishDiacritics() {
        assertEquals(Locale("pl"), ModelRuntimeText.localeForSpokenText("Cześć, jak się masz?"))
        assertEquals(Locale("pl"), ModelRuntimeText.localeForSpokenText("ŻŹĆ"))
        assertEquals(Locale("pl"), ModelRuntimeText.localeForSpokenText("line one\nzażółć gęślą jaźń"))
    }

    @Test
    fun localeDefaultsToUs() {
        assertEquals(Locale.US, ModelRuntimeText.localeForSpokenText(null))
        assertEquals(Locale.US, ModelRuntimeText.localeForSpokenText(""))
        assertEquals(Locale.US, ModelRuntimeText.localeForSpokenText("Hello world"))
        // Non-Polish diacritics do not trigger Polish.
        assertEquals(Locale.US, ModelRuntimeText.localeForSpokenText("café über naïve"))
        assertEquals(Locale("hi"), ModelRuntimeText.localeForSpokenText("नमस्ते"))
    }

    // titleFor

    @Test
    fun titleNullQuestionUsesFresh() {
        assertEquals("New conversation", ModelRuntimeText.titleFor(null, "New conversation"))
    }

    @Test
    fun titleCollapsesWhitespaceAndTrims() {
        assertEquals(
            "hello world again",
            ModelRuntimeText.titleFor("  hello \t\n  world\r\n again  ", "New conversation"),
        )
    }

    @Test
    fun titleEmptyAfterTrimUsesFresh() {
        assertEquals("New conversation", ModelRuntimeText.titleFor("", "New conversation"))
        assertEquals("New conversation", ModelRuntimeText.titleFor("  \t\n ", "New conversation"))
    }

    @Test
    fun titleNonBreakingSpaceSurvivesJavaTrim() {
        // Java trim() removes only chars <= ' '; NBSP (U+00A0) and the regex \s
        // class do not match it, so it is kept verbatim.
        assertEquals("\u00A0", ModelRuntimeText.titleFor("\u00A0", "New conversation"))
        assertEquals("\u00A0a\u00A0", ModelRuntimeText.titleFor("\u00A0a\u00A0", "New conversation"))
    }

    @Test
    fun titleExactlySixtyCharsKept() {
        val sixty = "a".repeat(60)
        assertEquals(sixty, ModelRuntimeText.titleFor(sixty, "New conversation"))
    }

    @Test
    fun titleOverSixtyCharsTruncatedWithEllipsis() {
        val sixtyOne = "a".repeat(61)
        assertEquals("a".repeat(57) + "…", ModelRuntimeText.titleFor(sixtyOne, "New conversation"))
        assertEquals(58, ModelRuntimeText.titleFor(sixtyOne, "New conversation").length)
    }

    @Test
    fun titleTruncationAfterWhitespaceCollapse() {
        val question = "word ".repeat(20)
        // Collapsed/trimmed title is 99 chars; first 57 chars plus ellipsis.
        assertEquals(
            "word ".repeat(11) + "wo…",
            ModelRuntimeText.titleFor(question, "New conversation"),
        )
    }
}
