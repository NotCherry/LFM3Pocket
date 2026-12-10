package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

class NeuralSpeakerDiarizationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun manifestPinsValidSha256DigestsAndSpaceMargin() {
        assertEquals(2, SpeakerDiarizationManifest.ALL_ARTIFACTS.size)
        val hex64 = Regex("^[0-9a-f]{64}$")
        for (art in SpeakerDiarizationManifest.ALL_ARTIFACTS) {
            assertTrue("${art.fileName} must have 64-char sha256", hex64.matches(art.sha256))
            assertTrue("${art.fileName} expectedBytes > 0", art.expectedBytes > 0L)
            assertTrue(art.downloadUrl.startsWith("https://"))
        }
        assertTrue(SpeakerDiarizationManifest.REQUIRED_FREE_BYTES > SpeakerDiarizationManifest.TOTAL_BYTES)
    }

    @Test
    fun storeDownloadVerifiesSha256SkipsVerifiedAndRejectsCorruption() {
        val segBytes = "fake-pyannote-onnx-payload".toByteArray()
        val embBytes = "fake-campplus-onnx-payload".toByteArray()
        val segArt = SpeakerDiarizationManifest.Artifact(
            fileName = "seg.onnx",
            downloadUrl = "https://example.invalid/seg.onnx",
            expectedBytes = segBytes.size.toLong(),
            sha256 = sha256Hex(segBytes),
        )
        val embArt = SpeakerDiarizationManifest.Artifact(
            fileName = "emb.onnx",
            downloadUrl = "https://example.invalid/emb.onnx",
            expectedBytes = embBytes.size.toLong(),
            sha256 = sha256Hex(embBytes),
        )
        val store = SpeakerDiarizationStore(tmp.newFolder("diar_store"))
        var openCount = 0
        val payloads = mapOf(segArt.fileName to segBytes, embArt.fileName to embBytes)

        store.downloadArtifacts(
            artifacts = listOf(segArt, embArt),
            cancelled = AtomicBoolean(false),
            openStream = { art ->
                openCount++
                ByteArrayInputStream(payloads.getValue(art.fileName)) to {}
            },
            onProgress = { _, _, _ -> },
        )
        assertEquals(2, openCount)
        assertTrue(store.fileFor(segArt).isFile)
        assertTrue(store.fileFor(embArt).isFile)

        // Retry skips already-verified files (whole-file skip semantics, ADR 0022 §6)
        store.downloadArtifacts(
            artifacts = listOf(segArt, embArt),
            cancelled = AtomicBoolean(false),
            openStream = { art ->
                openCount++
                ByteArrayInputStream(payloads.getValue(art.fileName)) to {}
            },
            onProgress = { _, _, _ -> },
        )
        assertEquals(2, openCount)

        // Corrupted stream fails SHA-256 and leaves no .partial behind
        val badArt = segArt.copy(fileName = "bad.onnx")
        try {
            store.downloadArtifacts(
                artifacts = listOf(badArt),
                cancelled = AtomicBoolean(false),
                openStream = { _ -> ByteArrayInputStream("CORRUPTED-pyannote-payload".toByteArray()) to {} },
                onProgress = { _, _, _ -> },
            )
            fail("Expected SHA-256 mismatch IOException")
        } catch (_: IOException) {
            assertFalse(store.partialFor(badArt).exists())
            assertFalse(store.fileFor(badArt).exists())
        }

        // Cancelled download throws CancellationException
        try {
            store.downloadArtifacts(
                artifacts = listOf(badArt),
                cancelled = AtomicBoolean(true),
                openStream = { _ -> ByteArrayInputStream(segBytes) to {} },
                onProgress = { _, _, _ -> },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertFalse(store.partialFor(badArt).exists())
        }
    }

    @Test
    fun parakeetTokensToTimedWordsGroupsPolishSubwordsWithMonotonicTimestamps() {
        val vocab = arrayOf(
            "<unk>",
            "<|pnc|>",
            "▁Cze",
            "ść",
            ",",
            "▁jak",
            "▁się",
            "▁masz",
            "?",
            "<blk>",
        )
        val timedTokens = listOf(
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 1, startFrame = 0, endFrame = 1),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 2, startFrame = 1, endFrame = 2),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 3, startFrame = 2, endFrame = 4),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 4, startFrame = 4, endFrame = 5),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 5, startFrame = 6, endFrame = 8),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 6, startFrame = 9, endFrame = 11),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 7, startFrame = 12, endFrame = 15),
            ParakeetTdtOnnxEngine.TimedToken(tokenId = 8, startFrame = 15, endFrame = 16),
        )

        val words = ParakeetTdtOnnxEngine.tokensToTimedWords(
            tokens = timedTokens,
            idToToken = vocab,
            frameMs = 80L,
            chunkOffsetMs = 1_000L,
            maxEndMs = 3_000L,
        )

        assertEquals(listOf("Cześć,", "jak", "się", "masz?"), words.map { it.text })
        assertEquals(1_080L, words[0].startMs)
        assertEquals(1_400L, words[0].endMs)
        assertEquals(1_480L, words[1].startMs)
        assertEquals(1_640L, words[1].endMs)
        assertEquals(1_960L, words[3].startMs)
        assertEquals(2_280L, words[3].endMs)
        for (i in 1 until words.size) {
            assertTrue("Words must be monotonic", words[i].startMs >= words[i - 1].startMs)
        }
    }

    @Test
    fun kaldiFbankProduces80ZeroMeanFiniteBinsAndGuardsShortAudio() {
        // Short audio (< 400 samples) returns 0 frames
        val emptyFeat = KaldiFbankExtractor.extract(FloatArray(200))
        assertEquals(0, emptyFeat.frameCount)
        assertEquals(0, emptyFeat.data.size)

        // 1.0 s tone @ 16 kHz -> 1 + (16000 - 400) / 160 = 98 frames x 80 bins
        val pcm = FloatArray(16_000) { i ->
            (0.4 * sin(2.0 * PI * 300.0 * i / 16_000.0) + 0.2 * sin(2.0 * PI * 1200.0 * i / 16_000.0)).toFloat()
        }
        val feat = KaldiFbankExtractor.extract(pcm, scaleToPcm16 = false, subtractGlobalMean = true)
        assertEquals(98, feat.frameCount)
        assertEquals(98 * 80, feat.data.size)
        assertTrue(feat.data.all { it.isFinite() })

        // Global CMN: every mel bin across time must have mean ~ 0
        for (m in 0 until KaldiFbankExtractor.NUM_MEL_BINS) {
            var sum = 0.0
            for (t in 0 until feat.frameCount) sum += feat.data[t * 80 + m].toDouble()
            assertTrue("Bin $m mean should be near 0", abs(sum / feat.frameCount) < 1e-4)
        }
    }

    @Test
    fun pyannotePowersetDecoderSeparatesCleanAndOverlapSpans() {
        // 100 frames (~1.6875 s):
        // frames 0..29  -> class 1 (s0 clean)
        // frames 30..49 -> class 4 (s0 + s1 overlap)
        // frames 50..89 -> class 2 (s1 clean)
        // frames 90..99 -> class 0 (silence)
        val numFrames = 100
        val logits = FloatArray(numFrames * PyannoteSegmentationEngine.NUM_POWERSET_CLASSES) { -10f }
        for (f in 0 until numFrames) {
            val cls = when (f) {
                in 0..29 -> 1
                in 30..49 -> 4
                in 50..89 -> 2
                else -> 0
            }
            logits[f * 7 + cls] = 0f
        }

        val win = PyannoteSegmentationEngine.decodePowersetWindow(
            logits = logits,
            numFrames = numFrames,
            windowStartMs = 0L,
            validDurationMs = 2_000L,
        )

        // s0 clean spans end before overlap; active spans include overlap
        assertTrue(win.cleanDurationMs(0) > 400L)
        assertTrue(win.activeDurationMs(0) > win.cleanDurationMs(0) + 250L)
        // s1 clean spans start after overlap; active spans include overlap
        assertTrue(win.cleanDurationMs(1) > 550L)
        assertTrue(win.activeDurationMs(1) > win.cleanDurationMs(1) + 250L)
        // s2 never active
        assertEquals(0L, win.activeDurationMs(2))
        // Overlap frames have both s0 and s1 bits set (0b011)
        assertEquals(0b011, win.frameMasks[35])
    }

    @Test
    fun neuralDiarizerResolvesPermutedLocalSpeakersAcrossOverlappingWindowsAndAlignsZeroPauseSwitch() {
        // 15 s recording covered by two 10 s windows (0..10s and 5..15s):
        // Speaker A talks 0..4s and 8..11s; Speaker B talks 4..8s (ZERO silence pause!) and 11..15s.
        // In window 1 (0..10s): local s0 = A, local s1 = B.
        // In window 2 (5..15s): local s0 = B, local s1 = A (PERMUTED local indices!).
        val framesPerWin = 589
        val frameMs = 10_000.0 / framesPerWin

        fun makeWindow(startMs: Long, endMs: Long, localMap: (ms: Double) -> Int): PyannoteSegmentationEngine.SegmentationWindow {
            val logits = FloatArray(framesPerWin * 7) { -10f }
            for (f in 0 until framesPerWin) {
                val tMs = startMs + f * frameMs
                val cls = localMap(tMs)
                logits[f * 7 + cls] = 0f
            }
            return PyannoteSegmentationEngine.decodePowersetWindow(
                logits = logits,
                numFrames = framesPerWin,
                windowStartMs = startMs,
                validDurationMs = endMs - startMs,
            )
        }

        val win0 = makeWindow(0L, 10_000L) { t ->
            when {
                t < 4_000.0 -> 1 // s0 = A
                t < 8_000.0 -> 2 // s1 = B
                else -> 1 // s0 = A
            }
        }
        val win1 = makeWindow(5_000L, 15_000L) { t ->
            when {
                t < 8_000.0 -> 1 // s0 = B (swapped!)
                t < 11_000.0 -> 2 // s1 = A (swapped!)
                else -> 1 // s0 = B (swapped!)
            }
        }

        val embA = FloatArray(192) { i -> if (i < 96) 1f else 0f }
        val embB = FloatArray(192) { i -> if (i >= 96) 1f else 0f }
        val enrolledDawid = EnrolledVoiceprint("prof_dawid", "Dawid", embA)

        val keys = listOf(
            NeuralSpeakerDiarizer.WindowSpeakerKey(0, 0), // A
            NeuralSpeakerDiarizer.WindowSpeakerKey(0, 1), // B
            NeuralSpeakerDiarizer.WindowSpeakerKey(1, 0), // B (swapped)
            NeuralSpeakerDiarizer.WindowSpeakerKey(1, 1), // A (swapped)
        )
        val embSegments = listOf(
            SpeakerEmbeddingSegment(0L, 4_000L, embA, isOverlap = false),
            SpeakerEmbeddingSegment(4_000L, 8_000L, embB, isOverlap = false),
            SpeakerEmbeddingSegment(5_000L, 8_000L, embB, isOverlap = false),
            SpeakerEmbeddingSegment(8_000L, 11_000L, embA, isOverlap = false),
        )

        val result = NeuralSpeakerDiarizer.clusterAndStitch(
            windows = listOf(win0, win1),
            keys = keys,
            embeddingSegments = embSegments,
            enrolledProfiles = listOf(enrolledDawid),
            totalDurationMs = 15_000L,
        )

        // Exactly 2 global speakers despite permuted local indices across windows
        assertEquals(2, result.centroids.size)
        assertEquals("Dawid", result.matchedProfiles["speaker_1"]?.displayName)
        assertTrue(result.speechRegions.isNotEmpty())

        // Align back-to-back Polish words across the 0 ms pause at 4000 ms and 8000 ms
        val words = listOf(
            TimedWord("Cześć,", 500L, 1_200L),
            TimedWord("tu", 1_300L, 1_800L),
            TimedWord("Dawid.", 1_900L, 3_500L),
            TimedWord("Hej,", 4_100L, 4_700L),
            TimedWord("wszystko", 4_800L, 5_600L),
            TimedWord("gra.", 5_700L, 7_200L),
            TimedWord("Super,", 8_200L, 9_100L),
            TimedWord("zaczynamy.", 9_200L, 10_400L),
            TimedWord("Jasne!", 11_500L, 12_800L),
        )
        val turns = TranscriptAligner.align(words, result.segments)
        assertEquals(4, turns.size)
        assertEquals("speaker_1", turns[0].speakerId)
        assertEquals("Cześć, tu Dawid.", turns[0].text)
        assertEquals("speaker_2", turns[1].speakerId)
        assertEquals("Hej, wszystko gra.", turns[1].text)
        assertEquals("speaker_1", turns[2].speakerId)
        assertEquals("Super, zaczynamy.", turns[2].text)
        assertEquals("speaker_2", turns[3].speakerId)
        assertEquals("Jasne!", turns[3].text)

        val names = OfflineSttDictationEngine.buildSpeakerNames(
            turns = turns,
            matchedProfiles = result.matchedProfiles,
            defaultSpeakerName = "Speaker 1",
            speakerNameFormatter = { idx -> "Speaker $idx" },
        )
        assertEquals("Dawid", names["speaker_1"])
        assertEquals("Speaker 2", names["speaker_2"])
    }

    @Test
    fun kaldiFbankMatchesKaldiNativeFbankGoldenReferenceWithin1e3() {
        // 100 ms deterministic dual-tone @ 16 kHz -> 8 frames x 80 bins.
        // Golden values generated directly by C++ kaldi-native-fbank (dither=0, povey, preemph=0.97,
        // remove_dc_offset=true, snip_edges=true, 80 HTK mel bins 20..8000 Hz, use_energy=false).
        val pcm = FloatArray(1_600) { i ->
            (0.4 * sin(2.0 * PI * 300.0 * i / 16_000.0) + 0.2 * sin(2.0 * PI * 1200.0 * i / 16_000.0)).toFloat()
        }
        val raw = KaldiFbankExtractor.extract(pcm, scaleToPcm16 = false, subtractGlobalMean = false)
        assertEquals(8, raw.frameCount)
        val probeBins = intArrayOf(0, 10, 20, 40, 60, 79)
        val goldenFrame0 = floatArrayOf(-6.134995f, 3.082054f, -12.281705f, -12.50918f, -15.942385f, -15.942385f)
        for (k in probeBins.indices) {
            val bin = probeBins[k]
            assertEquals(
                "Kaldi Fbank raw frame0 bin $bin must match kaldi-native-fbank",
                goldenFrame0[k],
                raw.data[bin],
                1e-3f,
            )
            assertEquals(
                "Kaldi Fbank raw frame4 bin $bin must match kaldi-native-fbank",
                goldenFrame0[k],
                raw.data[4 * 80 + bin],
                1e-3f,
            )
        }
    }

    @Test
    fun buildAsrSpeechRegionsAndMergeSpeechRegionsAreStrictlyDisjointAndPreserveVadSpeech() {
        // Overlapping segments + close turns + long monologue (> 24 s)
        val segs = listOf(
            DiarizationSegment("speaker_1", 0L, 12_000L),
            DiarizationSegment("speaker_2", 11_000L, 26_000L), // overlaps speaker_1 and crosses 24 s
            DiarizationSegment("speaker_1", 26_200L, 30_000L), // gap < 300 ms (padded regions touch)
        )
        val regions = NeuralSpeakerDiarizer.buildAsrSpeechRegions(segs, totalDurationMs = 40_000L, maxChunkMs = 24_000L)
        assertTrue(regions.size >= 2)
        for (i in 0 until regions.lastIndex) {
            assertTrue(
                "Regions must be strictly disjoint (no duplicate ASR): ${regions[i]} vs ${regions[i + 1]}",
                regions[i].second <= regions[i + 1].first,
            )
        }

        // Energy-VAD catches a quiet speaker at 34..37 s that pyannote missed
        val vadRegions = listOf(1_000L to 5_000L, 34_000L to 37_000L)
        val union = NeuralSpeakerDiarizer.mergeSpeechRegions(regions, vadRegions, totalDurationMs = 40_000L, maxChunkMs = 24_000L)
        assertTrue("Quiet VAD-only speech at 34..37 s must be preserved", union.any { (s, e) -> s <= 34_000L && e >= 37_000L })
        for (i in 0 until union.lastIndex) {
            assertTrue("Union regions must remain strictly disjoint", union[i].second <= union[i + 1].first)
        }
    }

    @Test
    fun buildSpeakerPureAsrWindowsResolvesOverlapsAndNeverOverlapsBoundaries() {
        val segs = listOf(
            DiarizationSegment("speaker_1", 0L, 5_000L),
            DiarizationSegment("speaker_1", 5_500L, 10_000L), // merges with prev (gap 500 ms <= 1200 ms)
            DiarizationSegment("speaker_2", 8_000L, 14_000L), // overlaps speaker_1 on 8..10 s!
            DiarizationSegment("speaker_1", 14_050L, 18_000L), // only 50 ms gap after speaker_2
        )
        val windows = NeuralSpeakerDiarizer.buildSpeakerPureAsrWindows(segs, totalDurationMs = 20_000L)
        assertTrue(windows.size >= 3)
        for (i in 0 until windows.lastIndex) {
            assertTrue(
                "Speaker-pure windows must be strictly disjoint (no duplicate text): ${windows[i]} vs ${windows[i + 1]}",
                windows[i].endMs <= windows[i + 1].startMs,
            )
        }
    }

    @Test
    fun effectiveDurationPreventsSparseShortSpansFromSeedingAhc() {
        val embA = FloatArray(192) { i -> if (i < 96) 1f else 0f }
        val embB = FloatArray(192) { i -> if (i >= 96) 1f else 0f }
        val noisyBlip = FloatArray(192) { i -> if (i % 2 == 0) 1f else -1f }

        // Blip has 2.3 s envelope (start=0, end=2300) but only 320 ms of actual speech -> NOT a clean seed!
        val segs = listOf(
            SpeakerEmbeddingSegment(0L, 2_300L, noisyBlip, isOverlap = false, effectiveDurationMs = 320L),
            SpeakerEmbeddingSegment(3_000L, 5_000L, embA, isOverlap = false, effectiveDurationMs = 2_000L),
            SpeakerEmbeddingSegment(6_000L, 8_000L, embB, isOverlap = false, effectiveDurationMs = 2_000L),
        )
        val clustered = SpeakerClusteringEngine.cluster(
            embeddings = segs,
            minCleanSegmentMs = NeuralSpeakerDiarizer.MIN_CLEAN_SEED_MS,
            clusterSimilarityThreshold = NeuralSpeakerDiarizer.CAM_PLUS_CLUSTER_THRESHOLD,
        )
        // Only the 2 genuine >= 800 ms segments seed clusters; the sparse 320 ms blip does NOT create a 3rd speaker
        assertEquals(2, clustered.centroids.size)
    }

    @Test
    fun centerWeightedVotingBreaksBoundaryDisagreementWithoutSyntheticOverlap() {
        val framesPerWin = 589
        val frameMs = 10_000.0 / framesPerWin
        // Window 0 (0..10 s): says local s0 = speaker_1 across 0..10 s
        // Window 1 (5..15 s): says local s0 = speaker_2 across 5..15 s (disagrees on 5..10 s!)
        fun constantWin(startMs: Long, endMs: Long): PyannoteSegmentationEngine.SegmentationWindow {
            val logits = FloatArray(framesPerWin * 7) { -10f }
            for (f in 0 until framesPerWin) logits[f * 7 + 1] = 0f
            return PyannoteSegmentationEngine.decodePowersetWindow(logits, framesPerWin, startMs, endMs - startMs)
        }
        val win0 = constantWin(0L, 10_000L)
        val win1 = constantWin(5_000L, 15_000L)
        val localToGlobal = mapOf(
            NeuralSpeakerDiarizer.WindowSpeakerKey(0, 0) to "speaker_1",
            NeuralSpeakerDiarizer.WindowSpeakerKey(1, 0) to "speaker_2",
        )
        val stitched = NeuralSpeakerDiarizer.stitchGlobalTimeline(listOf(win0, win1), localToGlobal, 15_000L)
        // Verify ZERO synthetic overlap between speaker_1 and speaker_2 on 5..10 s!
        val s1 = stitched.filter { it.speakerId == "speaker_1" }
        val s2 = stitched.filter { it.speakerId == "speaker_2" }
        assertTrue(s1.isNotEmpty() && s2.isNotEmpty())
        for (a in s1) {
            for (b in s2) {
                val overlap = minOf(a.endMs, b.endMs) - maxOf(a.startMs, b.startMs)
                assertTrue("Disagreement between 2 windows must not fabricate overlap (got ${overlap}ms)", overlap <= 0L)
            }
        }
    }

    @Test
    fun boundedAhcSeedCapHandlesLongRecordingWith1000Embeddings() {
        val embA = FloatArray(192) { i -> if (i < 96) 1f else 0f }
        val embB = FloatArray(192) { i -> if (i >= 96) 1f else 0f }
        val framesPerWin = 100
        val logits = FloatArray(framesPerWin * 7) { -10f }
        for (f in 0 until framesPerWin) logits[f * 7 + 1] = 0f
        val win = PyannoteSegmentationEngine.decodePowersetWindow(logits, framesPerWin, 0L, 10_000L)

        // 1,000 embeddings (simulating > 1 h recording) capped to 60 seeds for fast AHC
        val keys = ArrayList<NeuralSpeakerDiarizer.WindowSpeakerKey>(1_000)
        val embs = ArrayList<SpeakerEmbeddingSegment>(1_000)
        for (i in 0 until 1_000) {
            keys.add(NeuralSpeakerDiarizer.WindowSpeakerKey(0, i % 3))
            val t = i * 5_000L
            embs.add(
                SpeakerEmbeddingSegment(
                    startMs = t,
                    endMs = t + 2_000L,
                    embedding = if (i % 2 == 0) embA else embB,
                    isOverlap = false,
                    effectiveDurationMs = 2_000L,
                ),
            )
        }
        val res = NeuralSpeakerDiarizer.clusterAndStitch(
            windows = listOf(win),
            keys = keys,
            embeddingSegments = embs,
            enrolledProfiles = emptyList(),
            totalDurationMs = 10_000L,
            maxAhcSeeds = 60,
        )
        assertEquals(2, res.centroids.size)
        assertNotNull(res.centroids["speaker_1"])
        assertNotNull(res.centroids["speaker_2"])
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
