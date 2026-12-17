package com.notcherry.lfm3pocket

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

    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (!Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        return dir
    }
}
