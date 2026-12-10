package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pure-JVM unit tests for Wave 2 real-time live streaming ASR & 8-speaker diarization:
 * - [StreamingAudioRingBuffer] wrap-around, non-blocking overflow drops, PCM16 scaling
 * - [StreamingMelExtractor] 128-bin 10 ms Slaney mel carryover continuity & layout transpose
 * - [NemotronStreamingAsrManifest] & [NemotronStreamingDiarizerManifest] SHA-256 pinning
 * - [VerifiedOnnxPackStore] download, skip-verified, corruption rejection, and cancellation
 * - [NemotronStreamingDiarizer.SpeakerCacheManager] FIFO->cache compression & hysteresis segments
 * - [LiveDictationCoordinator.LiveCaptionSynchronizer] tentative/committed lag & punctuation commit
 */
class LiveDictationPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. StreamingAudioRingBuffer
    // -------------------------------------------------------------------------

    @Test
    fun ringBufferWrapAroundAndPcm16Scaling() {
        val ring = StreamingAudioRingBuffer(capacitySamples = 1_024)
        val pcm1 = ShortArray(700) { i -> ((i + 1) * 10).toShort() }
        val pushed1 = ring.pushPcm16(pcm1, pcm1.size)
        assertEquals(700, pushed1)
        assertEquals(700, ring.availableToRead())
        assertEquals(0L, ring.droppedCount())

        val out1 = FloatArray(500)
        assertEquals(500, ring.pop(out1, 500))
        assertEquals(10f / 32768f, out1[0], 1e-5f)
        assertEquals(5000f / 32768f, out1[499], 1e-5f)

        // Wrap around capacity=1024 (200 left + 700 new = 900 <= 1024)
        val pcm2 = ShortArray(700) { i -> ((i + 701) * 10).toShort() }
        assertEquals(700, ring.pushPcm16(pcm2, pcm2.size))
        assertEquals(900, ring.availableToRead())

        val out2 = FloatArray(900)
        assertEquals(900, ring.pop(out2, 900))
        assertEquals(5010f / 32768f, out2[0], 1e-5f)
        assertEquals(14000f / 32768f, out2[899], 1e-5f)
        assertEquals(0, ring.availableToRead())
    }

    @Test
    fun ringBufferDropsNonBlockinglyOnOverflowAndResetsCleanly() {
        val ring = StreamingAudioRingBuffer(capacitySamples = 1_024)
        val input = FloatArray(1_200) { it.toFloat() }
        val written = ring.pushFloats(input, input.size)
        assertEquals(1_024, written)
        assertEquals(176L, ring.droppedCount())

        ring.markClosed()
        assertTrue(ring.isClosed())

        ring.reset()
        assertFalse(ring.isClosed())
        assertEquals(0, ring.availableToRead())
        assertEquals(0L, ring.droppedCount())
    }

    // -------------------------------------------------------------------------
    // 2. StreamingMelExtractor (Shared 128-bin 10 ms log-mel front-end)
    // -------------------------------------------------------------------------

    @Test
    fun streamingMelExtractorProducesFinite128BinChunksAndValidTranspose() {
        val extractor = StreamingMelExtractor()
        val chunk560ms = FloatArray(LiveDictationCoordinator.CHUNK_SAMPLES_560MS) { i ->
            (0.25 * sin(2.0 * PI * 440.0 * i / StreamingMelExtractor.SAMPLE_RATE)).toFloat()
        }

        val c1 = extractor.acceptSamples(chunk560ms)
        val c2 = extractor.acceptSamples(chunk560ms)

        assertTrue("First 560ms chunk should yield ~54 mel frames (got ${c1.frameCount})", c1.frameCount in 52..57)
        assertEquals("Second 560ms chunk with carryover should yield 56 mel frames", 56, c2.frameCount)
        assertEquals(c2.frameCount * StreamingMelExtractor.NUM_MEL_BINS, c2.frameMajor.size)
        assertTrue("All mel values must be finite", c2.frameMajor.all { it.isFinite() })

        // Verify [T, 128] -> [128, T] transpose identity
        val cf = c2.toChannelFirst()
        assertEquals(c2.frameMajor.size, cf.size)
        for (t in 0 until c2.frameCount) {
            for (m in 0 until StreamingMelExtractor.NUM_MEL_BINS) {
                val frameMajorVal = c2.frameMajor[t * StreamingMelExtractor.NUM_MEL_BINS + m]
                val channelFirstVal = cf[m * c2.frameCount + t]
                assertEquals(frameMajorVal, channelFirstVal, 0f)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Manifests & VerifiedOnnxPackStore
    // -------------------------------------------------------------------------

    @Test
    fun manifestsHavePinnedRevisionsAndValidSha256() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        val hex40 = Regex("^[0-9a-f]{40}$")
        assertTrue(hex40.matches(NemotronStreamingAsrManifest.HF_REVISION))
        assertTrue(NemotronStreamingAsrManifest.REVISION_PIN.contains(NemotronStreamingAsrManifest.HF_REVISION))
        assertEquals(4, NemotronStreamingAsrManifest.ALL_ARTIFACTS.size)
        for (a in NemotronStreamingAsrManifest.ALL_ARTIFACTS) {
            assertTrue("Bad SHA-256 for ${a.fileName}", hex64.matches(a.sha256))
            assertTrue("Expected positive bytes for ${a.fileName}", a.expectedBytes > 0L)
            assertTrue(a.downloadUrl().contains(NemotronStreamingAsrManifest.HF_REVISION))
        }

        assertTrue(hex40.matches(NemotronStreamingDiarizerManifest.HF_REVISION))
        assertTrue(NemotronStreamingDiarizerManifest.REVISION_PIN.contains(NemotronStreamingDiarizerManifest.HF_REVISION))
        assertEquals(2, NemotronStreamingDiarizerManifest.ALL_ARTIFACTS.size)
        for (a in NemotronStreamingDiarizerManifest.ALL_ARTIFACTS) {
            assertTrue("Bad SHA-256 for ${a.fileName}", hex64.matches(a.sha256))
            assertTrue("Expected positive bytes for ${a.fileName}", a.expectedBytes > 0L)
            assertTrue(a.downloadUrl().contains(NemotronStreamingDiarizerManifest.HF_REVISION))
        }
    }

    @Test
    fun verifiedPackStoreDownloadsSkipsRejectsCorruptionAndCancels() {
        val payloadA = "nemotron-encoder-bytes".toByteArray()
        val payloadB = "nemotron-tokens-bytes".toByteArray()
        val entries = listOf(
            VerifiedOnnxPackStore.Entry("a.bin", "https://example.invalid/a.bin", payloadA.size.toLong(), sha256Hex(payloadA)),
            VerifiedOnnxPackStore.Entry("b.bin", "https://example.invalid/b.bin", payloadB.size.toLong(), sha256Hex(payloadB)),
        )
        val dir = tempFolder.newFolder("pack")
        val store = VerifiedOnnxPackStore(dir, ".complete", ".rev", "rev123", entries)
        assertFalse(store.isReady())

        var fetches = 0
        val bytesByUrl = mapOf(
            "https://example.invalid/a.bin" to payloadA,
            "https://example.invalid/b.bin" to payloadB,
        )
        store.downloadEntries(
            entries = entries,
            cancelled = AtomicBoolean(false),
            openStream = { entry ->
                fetches++
                ByteArrayInputStream(bytesByUrl.getValue(entry.downloadUrl)) to {}
            },
            onProgress = { _, _, _ -> },
        )
        assertEquals(2, fetches)
        assertTrue(store.isReady())

        // Re-running skips already-verified files (0 fetches)
        fetches = 0
        store.downloadEntries(
            entries = entries,
            cancelled = AtomicBoolean(false),
            openStream = { entry ->
                fetches++
                ByteArrayInputStream(bytesByUrl.getValue(entry.downloadUrl)) to {}
            },
            onProgress = { _, _, _ -> },
        )
        assertEquals(0, fetches)

        // Corruption rejection
        store.clear()
        assertFalse(store.isReady())
        var failedOnCorruption = false
        try {
            store.downloadEntries(
                entries = entries,
                cancelled = AtomicBoolean(false),
                openStream = { ByteArrayInputStream("corrupted-payload-data".toByteArray()) to {} },
                onProgress = { _, _, _ -> },
            )
        } catch (_: Exception) {
            failedOnCorruption = true
        }
        assertTrue("Corrupt SHA-256 must fail verification", failedOnCorruption)
        assertFalse(store.isReady())

        // Cancellation cleans up partials
        var cancelledThrew = false
        try {
            store.downloadEntries(
                entries = entries,
                cancelled = AtomicBoolean(true),
                openStream = { entry -> ByteArrayInputStream(bytesByUrl.getValue(entry.downloadUrl)) to {} },
                onProgress = { _, _, _ -> },
            )
        } catch (_: CancellationException) {
            cancelledThrew = true
        }
        assertTrue(cancelledThrew)
        assertFalse(File(dir, "a.bin.partial").exists())
    }

    // -------------------------------------------------------------------------
    // 4. NemotronStreamingDiarizer SpeakerCacheManager & Hysteresis
    // -------------------------------------------------------------------------

    @Test
    fun speakerCacheManagerCompressesBoundedCacheBeyondFifoAndMaxCache() {
        val constants = NemotronStreamingDiarizer.Constants(
            hiddenSize = 4,
            numSpeakers = 4,
            speakerCacheLength = 12,
            fifoLength = 6,
        )
        val cache = NemotronStreamingDiarizer.SpeakerCacheManager(constants)
        assertEquals(0, cache.contextLength())

        // Feed 10 chunks of 4 frames each (40 frames total > fifo 6 + maxCache 12)
        for (step in 0 until 10) {
            val embeds = FloatArray(4 * 4) { idx -> (step * 10 + idx).toFloat() }
            val probs = FloatArray(4 * 4) { 0.1f }
            // Highlight speaker (step % 4)
            for (f in 0 until 4) probs[f * 4 + (step % 4)] = 0.95f
            cache.update(embeds, probs, 4)
            assertTrue("FIFO must never exceed maxFifo", cache.numFifoFrames <= constants.fifoLength)
            assertTrue("Cache must never exceed maxCache", cache.numCacheFrames <= constants.speakerCacheLength)
        }

        assertEquals(constants.fifoLength, cache.numFifoFrames)
        assertEquals(constants.speakerCacheLength, cache.numCacheFrames)
        val ctx = cache.buildContextEmbeds()
        assertEquals((constants.fifoLength + constants.speakerCacheLength) * constants.hiddenSize, ctx.size)

        cache.reset()
        assertEquals(0, cache.contextLength())
    }

    @Test
    fun diarizerProbsToSegmentsAppliesHysteresisAndPreservesOverlap() {
        val numFrames = 80 // 800 ms @ 10 ms/frame
        val numSpk = 8
        val probs = FloatArray(numFrames * numSpk) { 0.05f }

        // Speaker 1 active 0..500 ms (onset 0.85, brief dip to 0.40 stays active due to 0.35 offset)
        for (f in 0 until 50) {
            probs[f * numSpk + 0] = if (f in 20..25) 0.40f else 0.85f
        }
        // Speaker 2 overlaps 300..750 ms
        for (f in 30 until 75) {
            probs[f * numSpk + 1] = 0.88f
        }

        val segs = NemotronStreamingDiarizer.probsToSegments(
            probs = probs,
            numFrames = numFrames,
            numSpeakers = numSpk,
            startTimeMs = 1_000L,
        )
        assertEquals(2, segs.size)
        val s1 = segs.first { it.speakerId == "speaker_1" }
        val s2 = segs.first { it.speakerId == "speaker_2" }
        assertEquals(1_000L, s1.startMs)
        assertEquals(1_500L, s1.endMs)
        assertEquals(1_300L, s2.startMs)
        assertEquals(1_750L, s2.endMs)
    }

    // -------------------------------------------------------------------------
    // 5. LiveDictationCoordinator.LiveCaptionSynchronizer
    // -------------------------------------------------------------------------

    @Test
    fun liveCaptionSynchronizerCommitsOnPunctuationOrLagAndFinalizesAll() {
        val sync = LiveDictationCoordinator.LiveCaptionSynchronizer(commitLagMs = 1_200L)

        // Step 1: Recent unfinished utterance -> tentative tail only
        val snap1 = sync.ingest(
            newWords = listOf(
                TimedWord("Cześć", 0L, 400L),
                TimedWord("wszystkim", 450L, 900L),
            ),
            newSegments = listOf(DiarizationSegment("speaker_1", 0L, 1_000L)),
            streamCursorMs = 1_120L,
        )
        assertEquals(0, snap1.committedTurns.size)
        assertNotNull(snap1.tentativeTurn)
        assertTrue(snap1.tentativeTurn!!.isProvisional)
        assertEquals("speaker_1", snap1.tentativeTurn!!.speakerId)

        // Step 2: Speaker 1 finishes sentence with period -> commits immediately!
        val snap2 = sync.ingest(
            newWords = listOf(TimedWord("dzisiaj.", 950L, 1_400L)),
            newSegments = listOf(DiarizationSegment("speaker_1", 1_000L, 1_500L)),
            streamCursorMs = 1_680L,
        )
        assertEquals(1, snap2.committedTurns.size)
        assertNull(snap2.tentativeTurn)
        assertFalse(snap2.committedTurns[0].isProvisional)

        // Step 3: Speaker 2 starts speaking -> speaker 1 stays committed, speaker 2 is tentative
        val snap3 = sync.ingest(
            newWords = listOf(TimedWord("Hej", 2_000L, 2_400L)),
            newSegments = listOf(DiarizationSegment("speaker_2", 1_900L, 2_500L)),
            streamCursorMs = 2_600L,
        )
        assertEquals(1, snap3.committedTurns.size)
        assertNotNull(snap3.tentativeTurn)
        assertEquals("speaker_2", snap3.tentativeTurn!!.speakerId)
        assertEquals(2, snap3.detectedSpeakerCount)

        // Step 4: Stop recording -> finalizeAll commits tentative turn
        val snapFinal = sync.ingest(
            newWords = emptyList(),
            newSegments = emptyList(),
            streamCursorMs = 2_800L,
            finalizeAll = true,
        )
        assertEquals(2, snapFinal.committedTurns.size)
        assertNull(snapFinal.tentativeTurn)
        assertTrue(snapFinal.committedTurns.all { !it.isProvisional })
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
