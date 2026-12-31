package com.notcherry.lfm3pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class RecommendedModelCardContractTest {
    private val requiredKeys = listOf(
        "rec_model_title",
        "rec_model_privacy_note",
        "rec_model_cta_download",
        "rec_model_cta_resume",
        "rec_model_cta_retry",
        "rec_model_cta_discard",
        "rec_model_blocked_ram",
        "rec_model_blocked_storage",
        "rec_model_err_no_network",
        "rec_model_err_sha_mismatch",
        "rec_model_err_interrupted",
        "rec_model_eta_minutes",
        "rec_model_eta_seconds",
        "rec_model_kicker_recommended",
        "rec_model_kicker_compact",
        "rec_model_kicker_downloading",
        "rec_model_kicker_paused",
        "rec_model_kicker_unavailable",
        "rec_model_step_model",
        "rec_model_step_projector",
        "rec_model_progress_saved",
        "rec_model_blocked_title",
        "rec_model_cta_choose_manually",
        "model_row_active_heading",
        "model_row_startup_heading",
        "model_row_startup_default",
        "model_row_startup_mode",
        "model_row_startup_none",
        "model_row_link_tag",
        "model_row_copy_tag",
    )

    @Test
    fun allFiveLocalesDefineRecommendedModelStrings() {
        val root = repoRoot()
        for (dir in listOf("values", "values-pl", "values-es", "values-pt-rBR", "values-de")) {
            val content = root.resolve("app/src/main/res/$dir/strings.xml").toFile().readText()
            for (key in requiredKeys) {
                assertTrue("Missing key $key in $dir/strings.xml", content.contains("name=\"$key\""))
            }
        }
    }

    @Test
    fun cardExposesTestTagsAndPreservesManualSettingsEntry() {
        val root = repoRoot()
        val card = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/RecommendedModelCard.kt")
            .toFile()
            .readText()
        assertTrue(card.contains("chat_empty_download_recommended"))
        assertTrue(card.contains("chat_empty_open_settings"))
        assertTrue(card.contains("chat_empty_download_cancel"))
        assertTrue(card.contains("chat_empty_download_retry"))
        assertTrue(card.contains("R.string.rec_model_privacy_note"))
    }

    @Test
    fun modelHubFollows2APillAndHairlineStandard() {
        val root = repoRoot()
        val card = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/RecommendedModelCard.kt")
            .toFile()
            .readText()
        assertFalse("RecommendedModelCard must not use nested shapes.large boxes", card.contains("shapes.large"))
        assertFalse("RecommendedModelCard must not use borderStrong outlines", card.contains("borderStrong"))
        assertTrue(
            "RecommendedModelCard primary CTA uses shape = CircleShape pill",
            card.contains("shape = CircleShape"),
        )
        assertTrue("CancelButton must use quiet dangerTextColors()", card.contains("dangerTextColors()"))
        assertFalse(
            "Decorative chevrons must not be concatenated into spoken button labels",
            card.contains("+ \" ›\""),
        )
        assertFalse(
            "CompletedBody must not pair Loaded kicker with Loading title",
            card.substringAfter("private fun CompletedBody").contains("model_status_loaded"),
        )

        val section = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ModelImportSettingsSection.kt")
            .toFile()
            .readText()
        assertFalse("Model screen must use flatSection, not settingsCard", section.contains("settingsCard("))
        assertTrue("Final row before footnote must set showDivider = false", section.contains("showDivider = false"))
        assertTrue(
            "Recommended prompt collapses once saved models exist",
            section.contains("recommendedSlot?.visibility"),
        )

        val panel = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ModelManagerPanel.kt")
            .toFile()
            .readText()
        assertFalse(
            "Localized strings must not be force-lowercased",
            panel.contains("it.lowercase("),
        )

        for (dir in listOf("values", "values-pl", "values-es", "values-pt-rBR", "values-de")) {
            val strings = root.resolve("app/src/main/res/$dir/strings.xml").toFile().readText()
            assertFalse("Decorative star glyph must be removed in $dir/strings.xml", strings.contains("★"))
            assertFalse(
                "Dead string model_row_manage_actions must be removed in $dir/strings.xml",
                strings.contains("model_row_manage_actions"),
            )
        }
    }

    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (!Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        return dir
    }
}
