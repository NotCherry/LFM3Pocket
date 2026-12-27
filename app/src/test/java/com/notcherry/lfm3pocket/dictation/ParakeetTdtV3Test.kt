package com.notcherry.lfm3pocket.dictation

import com.notcherry.lfm3pocket.SpeechInputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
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
    fun melSpectrogramTailPaddingDoesNotSkewRealFrameNormalization() {
        // 0.5 s tone @ 16 kHz (8000 samples -> 48 real frames)
        val pcm = FloatArray(8_000) { i -> (sin(2.0 * PI * 523.25 * i / 16_000.0) * 0.4).toFloat() }
        val unpadded = ParakeetMelSpectrogram.extract(pcm, appendTailPadding = false)
        val padded = ParakeetMelSpectrogram.extract(pcm, appendTailPadding = true)

        assertTrue(padded.frameCount > unpadded.frameCount)
        // Real frames must match identically regardless of 2 s tail padding
        for (m in 0 until ParakeetMelSpectrogram.NUM_MEL_BINS) {
            val unpadOff = m * unpadded.frameCount
            val padOff = m * padded.frameCount
            for (t in 0 until unpadded.frameCount) {
                assertEquals(
                    "Mel bin $m frame $t must not be shifted by tail silence",
                    unpadded.data[unpadOff + t],
                    padded.data[padOff + t],
                    1e-5f,
                )
            }
            // Tail frames beyond realFrameCount must be zeroed
            for (t in unpadded.frameCount until padded.frameCount) {
                assertEquals(0f, padded.data[padOff + t], 0f)
            }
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
    fun tokensToTimedWordsFlushesOnStandaloneSentencePieceSpace() {
        val vocab = arrayOf("<unk>", "▁", "After", "early", "▁nightfall", "<blk>")
        val words = ParakeetTdtOnnxEngine.tokensToTimedWords(
            tokens = listOf(
                ParakeetTdtOnnxEngine.TimedToken(2, 0, 2),
                ParakeetTdtOnnxEngine.TimedToken(1, 2, 3),
                ParakeetTdtOnnxEngine.TimedToken(3, 3, 5),
                ParakeetTdtOnnxEngine.TimedToken(4, 5, 8),
            ),
            idToToken = vocab,
            frameMs = 80L,
            chunkOffsetMs = 0L,
            maxEndMs = 1_000L,
        )
        assertEquals(listOf("After", "early", "nightfall"), words.map { it.text })
    }

    @Test
    fun tdtGreedyDecoderHandlesMultiStepSkipBlankDurZeroAndMaxSymbolsCap() {
        val vocabSize = 4 // tokens 0, 1, 2; blankId = 3
        val blankId = 3
        val durCount = 5 // DURATIONS = [0, 1, 2, 3, 4]
        val cancelled = AtomicBoolean(false)

        fun logitsFor(token: Int, durIdx: Int): FloatArray =
            FloatArray(vocabSize + durCount).apply {
                this[token] = 10f
                this[vocabSize + durIdx] = 10f
            }

        // Test 1: token=1 with dur=0, then token=2 with dur=2 (skips frame 1 -> frame 2),
        // then blank with dur=0 (must advance by 1 -> frame 3), then token=0 with dur=1 (ends at 4).
        var callCount = 0
        val emitted = ParakeetTdtOnnxEngine.decodeTdtGreedy(
            encFrames = 4,
            vocabSize = vocabSize,
            blankId = blankId,
            cancelled = cancelled,
            evalJoinerAtFrame = { frame ->
                callCount++
                when {
                    frame == 0 && callCount == 1 -> logitsFor(1, 0) // emit 1, stay on frame 0
                    frame == 0 && callCount == 2 -> logitsFor(2, 2) // emit 2, skip to frame 2
                    frame == 2 -> logitsFor(blankId, 0)             // blank with dur=0 -> advance to 3
                    frame == 3 -> logitsFor(0, 1)                   // emit 0, advance to 4
                    else -> fail("Unexpected frame $frame").let { FloatArray(0) }
                }
            },
            onEmitToken = {},
        )
        assertEquals(listOf(1, 2, 0), emitted)

        // Test 2: MAX_SYMBOLS_PER_STEP cap prevents infinite loop when dur=0 repeats
        var callsPerStep = 0
        val capped = ParakeetTdtOnnxEngine.decodeTdtGreedy(
            encFrames = 1,
            vocabSize = vocabSize,
            blankId = blankId,
            cancelled = cancelled,
            evalJoinerAtFrame = {
                callsPerStep++
                logitsFor(1, 0)
            },
            onEmitToken = {},
        )
        assertEquals(10, capped.size)
        assertEquals(10, callsPerStep)

        // Test 3: invalid logits length throws IllegalArgumentException
        try {
            ParakeetTdtOnnxEngine.decodeTdtGreedy(
                encFrames = 1,
                vocabSize = vocabSize,
                blankId = blankId,
                cancelled = cancelled,
                evalJoinerAtFrame = { FloatArray(vocabSize + 2) },
                onEmitToken = {},
            )
            fail("Expected IllegalArgumentException on mismatched joiner output size")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun resolveActiveBackendHonorsChoiceAndFallbacks() {
        // AUTO prefers Parakeet -> tstt -> Whistle -> none
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(true, null),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.AUTO, true, true, true),
        )
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.AUTO, false, true, true),
        )
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.AUTO, false, false, true),
        )
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, null),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.AUTO, false, false, false),
        )

        // Explicit TSTT overrides installed Parakeet
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.TSTT, true, true, true),
        )
        // Explicit WHISTLE overrides installed Parakeet & tstt
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, SpeechInputMode.CACTUS_WHISTLE_STT),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.WHISTLE, true, true, true),
        )
        // Explicit PARAKEET_V3 falls back to tstt if Parakeet is removed
        assertEquals(
            OfflineSttDictationEngine.Companion.ResolvedAsrBackend(false, SpeechInputMode.TSTT_STT),
            OfflineSttDictationEngine.resolveActiveBackend(DictationAsrChoice.PARAKEET_V3, false, true, false),
        )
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

    @Test
    fun storeDownloadVerifiesSha256SizeAndCleansUpPartialsOnFailureOrCancel() {
        val goodPayload = "hello-parakeet-v3".toByteArray(Charsets.UTF_8)
        val goodSha = MessageDigest.getInstance("SHA-256")
            .digest(goodPayload)
            .joinToString("") { "%02x".format(it) }
        val artifact = ParakeetTdtV3Manifest.Artifact(
            fileName = "tokens.txt",
            expectedBytes = goodPayload.size.toLong(),
            sha256 = goodSha,
        )

        // 1. Bad SHA-256 rejects and leaves no .partial files
        val dirBadSha = tmp.newFolder("parakeet-bad-sha")
        val storeBadSha = ParakeetTdtV3Store(dirBadSha)
        try {
            storeBadSha.downloadArtifacts(
                artifacts = listOf(artifact),
                cancelled = AtomicBoolean(false),
                openStream = { ByteArrayInputStream("WRONG-parakeet-v3".toByteArray(Charsets.UTF_8)) to {} },
                onProgress = { _, _, _ -> },
            )
            fail("Expected IOException on SHA-256 mismatch")
        } catch (_: IOException) {
            // expected
        }
        assertFalse(storeBadSha.fileFor(artifact).exists())
        assertFalse(storeBadSha.partialFor(artifact).exists())
        assertNull(dirBadSha.listFiles()?.firstOrNull { it.name.endsWith(".partial") })

        // 2. Wrong byte count rejects and leaves no .partial files
        val dirBadSize = tmp.newFolder("parakeet-bad-size")
        val storeBadSize = ParakeetTdtV3Store(dirBadSize)
        try {
            storeBadSize.downloadArtifacts(
                artifacts = listOf(artifact),
                cancelled = AtomicBoolean(false),
                openStream = { ByteArrayInputStream("short".toByteArray(Charsets.UTF_8)) to {} },
                onProgress = { _, _, _ -> },
            )
            fail("Expected IOException on byte count mismatch")
        } catch (_: IOException) {
            // expected
        }
        assertFalse(storeBadSize.fileFor(artifact).exists())
        assertFalse(storeBadSize.partialFor(artifact).exists())

        // 3. Cancellation throws CancellationException and cleans up .partial files
        val dirCancel = tmp.newFolder("parakeet-cancel")
        val storeCancel = ParakeetTdtV3Store(dirCancel)
        val cancelFlag = AtomicBoolean(true)
        try {
            storeCancel.downloadArtifacts(
                artifacts = listOf(artifact),
                cancelled = cancelFlag,
                openStream = { ByteArrayInputStream(goodPayload) to {} },
                onProgress = { _, _, _ -> },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse(storeCancel.fileFor(artifact).exists())
        assertFalse(storeCancel.partialFor(artifact).exists())

        // 4. Valid payload succeeds and commits atomically
        val dirOk = tmp.newFolder("parakeet-ok")
        val storeOk = ParakeetTdtV3Store(dirOk)
        storeOk.downloadArtifacts(
            artifacts = listOf(artifact),
            cancelled = AtomicBoolean(false),
            openStream = { ByteArrayInputStream(goodPayload) to {} },
            onProgress = { _, _, _ -> },
        )
        assertTrue(storeOk.fileFor(artifact).isFile)
        assertEquals(goodPayload.size.toLong(), storeOk.fileFor(artifact).length())
        assertFalse(storeOk.partialFor(artifact).exists())
    }
}

