package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [DraftModelManifest] curated `lfm3-drafters` presets. */
class DraftModelManifestTest {
    @Test
    fun allFourPresetsHavePinnedRevisionsValidSha256AndResolveUrls() {
        val presets = DraftModelManifest.Preset.entries
        assertEquals(4, presets.size)
        assertEquals(4, presets.map { it.id }.toSet().size)
        assertEquals(4, presets.map { it.fileName }.toSet().size)

        val sha256Regex = Regex("^[0-9a-f]{64}$")
        val commitRegex = Regex("^[0-9a-f]{40}$")
        for (preset in presets) {
            assertTrue("Expected positive size for ${preset.id}", preset.expectedBytes > 0L)
            assertTrue("Expected .gguf filename for ${preset.id}", preset.fileName.endsWith(".gguf"))
            assertTrue("Expected 40-char commit rev for ${preset.id}", commitRegex.matches(preset.hfRevision))
            assertTrue("Expected 64-char hex sha256 for ${preset.id}", sha256Regex.matches(preset.sha256))
            assertEquals(
                "https://huggingface.co/${preset.hfRepo}/resolve/${preset.hfRevision}/${preset.fileName}",
                preset.resolveUrl(),
            )
        }
    }

    @Test
    fun fromIdResolvesExactCaseInsensitiveAndFallsBackToDefault() {
        for (preset in DraftModelManifest.Preset.entries) {
            assertEquals(preset, DraftModelManifest.fromId(preset.id))
            assertEquals(preset, DraftModelManifest.fromId("  ${preset.id.uppercase()}  "))
            assertEquals(preset, DraftModelManifest.fromId(preset.name))
        }
        assertNull(DraftModelManifest.fromId(null))
        assertNull(DraftModelManifest.fromId(""))
        assertNull(DraftModelManifest.fromId("unknown-preset"))
        assertEquals(
            DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M,
            DraftModelManifest.fromIdOrDefault("unknown-preset"),
        )
        assertNotNull(DraftModelManifest.fromIdOrDefault(null))
    }

    @Test
    fun recommendForLoadedModelMatchesVisionAndTextFamilies() {
        assertEquals(
            DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M,
            DraftModelManifest.recommendForLoadedModel("LFM3-1.7B-Q4_K_M.gguf", hasVisionProjector = false),
        )
        assertEquals(
            DraftModelManifest.Preset.LFM3_1_7B_DFLASH2_Q4_K_M,
            DraftModelManifest.recommendForLoadedModel(null, hasVisionProjector = false),
        )
        assertEquals(
            DraftModelManifest.Preset.LFM3_VL_2B_DFLASH2_Q4_K_M,
            DraftModelManifest.recommendForLoadedModel("LFM3-VL-2B-Q4_K_M.gguf", hasVisionProjector = false),
        )
        assertEquals(
            DraftModelManifest.Preset.LFM3_VL_2B_DFLASH2_Q4_K_M,
            DraftModelManifest.recommendForLoadedModel("custom-model.gguf", hasVisionProjector = true),
        )
    }
}
