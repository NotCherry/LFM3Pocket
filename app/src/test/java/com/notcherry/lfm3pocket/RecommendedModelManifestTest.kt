package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendedModelManifestTest {
    private val sha256Regex = Regex("^[0-9a-f]{64}$")
    private val revisionRegex = Regex("^[0-9a-f]{40}$")
    private val pinnedUrlRegex = Regex("^https://huggingface\\.co/LiquidAI/[^/]+/resolve/[0-9a-f]{40}/.+\\.gguf$")

    @Test
    fun allRevisionsAreFullFortyCharHexCommits() {
        assertTrue(revisionRegex.matches(RecommendedModelManifest.TEXT_HF_REVISION))
        assertTrue(revisionRegex.matches(RecommendedModelManifest.OMNI_HF_REVISION))
    }

    @Test
    fun allVariantsHaveUniqueIdsAndValidPinnedFiles() {
        val ids = mutableSetOf<String>()
        for (variant in RecommendedModelManifest.ALL_BY_PREFERENCE) {
            assertTrue("Duplicate variant id: ${variant.id}", ids.add(variant.id))
            assertTrue("Variant must have at least one file", variant.files.isNotEmpty())
            assertEquals(RecommendedModelManifest.LICENSE_NAME, variant.licenseName)
            assertEquals(1, variant.files.count { !it.isProjector })
            if (variant.isOmni) {
                assertNotNull("Omni variant must include mmproj", variant.projectorFile)
            } else {
                assertEquals(null, variant.projectorFile)
            }
            for (file in variant.files) {
                assertTrue("URL must be pinned HF resolve: ${file.url}", pinnedUrlRegex.matches(file.url))
                assertTrue("Invalid SHA-256 for ${file.fileName}", sha256Regex.matches(file.expectedSha256))
                assertTrue("Size must be positive for ${file.fileName}", file.sizeBytes > 0L)
            }
        }
    }

    @Test
    fun byIdResolvesKnownVariantsAndReturnsNullForUnknown() {
        assertEquals(
            RecommendedModelManifest.OMNI_Q4_K_M,
            RecommendedModelManifest.byId(RecommendedModelManifest.ID_OMNI_Q4_K_M),
        )
        assertEquals(
            RecommendedModelManifest.TEXT_QAD_Q4_0,
            RecommendedModelManifest.byId(RecommendedModelManifest.ID_TEXT_QAD_Q4_0),
        )
        assertEquals(null, RecommendedModelManifest.byId("nonexistent"))
        assertEquals(null, RecommendedModelManifest.byId(null))
        assertFalse(RecommendedModelManifest.TEXT_QAD_Q4_0.isOmni)
        assertTrue(RecommendedModelManifest.OMNI_Q4_K_M.isOmni)
    }
}
