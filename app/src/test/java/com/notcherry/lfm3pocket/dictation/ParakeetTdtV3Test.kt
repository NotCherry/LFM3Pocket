package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ParakeetTdtV3Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun manifestPinsValidSha256DigestsAndRevisionUrls() {
        assertEquals(4, ParakeetTdtV3Manifest.ALL_ARTIFACTS.size)
        val hex64 = Regex("^[0-9a-f]{64}$")
        for (art in ParakeetTdtV3Manifest.ALL_ARTIFACTS) {
            assertTrue("${art.fileName} must have 64-char sha256", hex64.matches(art.sha256))
            assertTrue("${art.fileName} expectedBytes > 0", art.expectedBytes > 0L)
            assertTrue(art.downloadUrl().contains(ParakeetTdtV3Manifest.HF_REVISION))
        }
        assertTrue(ParakeetTdtV3Manifest.REQUIRED_FREE_BYTES > ParakeetTdtV3Manifest.TOTAL_BYTES)
    }

    @Test
    fun melSpectrogramProduces128NormalizedBinsWithFiniteValues() {
        // 1.0 s 440 Hz tone @ 16 kHz
        val pcm = FloatArray(16_000) { i -> (sin(2.0 * PI * 440.0 * i / 16_000.0) * 0.5).toFloat() }
        val feat = ParakeetMelSpectrogram.extract(pcm, appendTailPadding = false)
        // 1 + (16000 - 400) / 160 = 98 frames
        assertEquals(98, feat.frameCount)
        assertEquals(128 * 98, feat.data.size)
        assertTrue(feat.data.all { it.isFinite() })

        // Per-feature normalization: each mel bin across time should have mean ~ 0
        for (m in 0 until 128) {
            var sum = 0.0
            val off = m * feat.frameCount
            for (t in 0 until feat.frameCount) sum += feat.data[off + t].toDouble()
            assertTrue("Bin $m mean should be near 0", abs(sum / feat.frameCount) < 1e-3)
        }
    }

    @Test
    fun decodeTokensPreservesPolishDiacriticsAndStripsSpecialTokens() {
        val vocab = arrayOf(
            "<unk>",
            "<|nospeech|>",
            "<|pnc|>",
            "▁Cześć",
            ",",
            "▁Łódź",
            "▁żółć",
            "!",
            "<blk>",
        )
        val text = ParakeetTdtOnnxEngine.decodeTokensToText(
            listOf(2, 3, 4, 5, 6, 7, 8),
            vocab,
        )
        assertEquals("Cześć, Łódź żółć!", text)
    }

    @Test
    fun storeReportsNotReadyUntilAllFilesAndMarkerMatch() {
        val dir = tmp.newFolder("parakeet")
        val store = ParakeetTdtV3Store(dir)
        assertFalse(store.isReady())

        // Writing marker alone without expected file sizes is not ready
        store.markComplete()
        assertFalse(store.isReady())

        store.clear()
        assertFalse(store.isReady())
        assertEquals("", store.storedRevision())
    }
}
