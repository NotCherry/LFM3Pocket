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
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure-JVM unit tests for Wave 2 real-time live streaming ASR & 8-speaker diarization:
 * - [StreamingAudioRingBuffer] wrap-around, non-blocking overflow drops, `popWithGap`, PCM16 scaling
 * - [StreamingMelExtractor] 128-bin 10 ms Slaney mel golden batch-vs-streaming continuity & transpose
 * - [NemotronStreamingAsrEngine.PromptTable], [NemotronStreamingAsrEngine.FixedMelChunker], & I/O validation
 * - [NemotronStreamingAsrManifest] & [NemotronStreamingDiarizerManifest] SHA-256 pinning
 * - [VerifiedOnnxPackStore] download, skip-verified, corruption rejection, and cancellation
 * - [NemotronStreamingDiarizer.SpeakerCacheManager] exact `probs <-> embeds` pairing & compression
 * - [NemotronStreamingDiarizer.StreamingHysteresisDecoder] cross-chunk continuity & overlap
 * - [LiveDictationCoordinator.LiveCaptionSynchronizer] incremental O(N) freezing & stability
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
    fun ringBufferDropsNonBlockinglyReportsGapAndResetsCleanly() {
        val ring = StreamingAudioRingBuffer(capacitySamples = 1_024)
        val input = FloatArray(1_200) { it.toFloat() }
        val written = ring.pushFloats(input, input.size)
        assertEquals(1_024, written)
        assertEquals(176L, ring.droppedCount())

        // popWithGap reports exact drop gap once, then clears unreported counter
        val dst = FloatArray(512)
        val pop1 = ring.popWithGap(dst, 512)
        assertEquals(512, pop1.samplesRead)
        assertEquals(176L, pop1.droppedBeforeRead)

        val pop2 = ring.popWithGap(dst, 512)
        assertEquals(512, pop2.samplesRead)
        assertEquals(0L, pop2.droppedBeforeRead)

        ring.markClosed()
        assertTrue(ring.isClosed())

        ring.reset()
        assertFalse(ring.isClosed())
        assertEquals(0, ring.availableToRead())
        assertEquals(0L, ring.droppedCount())
    }

    @Test
    fun ringBufferDefaultCapacityCoversColdOnnxOpenAndDiarizerBacklogGateWorks() {
        assertTrue(
            "Default ring buffer must hold at least 10 s of 16 kHz audio",
            StreamingAudioRingBuffer.DEFAULT_CAPACITY_SAMPLES >= 160_000,
        )
        assertTrue(
            LiveDictationCoordinator.shouldRunLiveDiarizer(
                mode = ThermalExecutionMode.NORMAL,
                hasDiarizer = true,
                backlogSamples = LiveDictationCoordinator.DIARIZER_BACKLOG_SKIP_SAMPLES - 1,
            ),
        )
        assertFalse(
            LiveDictationCoordinator.shouldRunLiveDiarizer(
                mode = ThermalExecutionMode.NORMAL,
                hasDiarizer = true,
                backlogSamples = LiveDictationCoordinator.DIARIZER_BACKLOG_SKIP_SAMPLES,
            ),
        )
        assertFalse(
            LiveDictationCoordinator.shouldRunLiveDiarizer(
                mode = ThermalExecutionMode.THROTTLED,
                hasDiarizer = true,
                backlogSamples = 0,
            ),
        )
        assertFalse(
            LiveDictationCoordinator.shouldRunLiveDiarizer(
                mode = ThermalExecutionMode.NORMAL,
                hasDiarizer = false,
                backlogSamples = 0,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 2. StreamingMelExtractor (Golden Batch vs Streaming Continuity)
    // -------------------------------------------------------------------------

    @Test
    fun streamingMelExtractorMatchesSinglePassBatchBitCompatiblyAndTransposes() {
        // Generate 1.68 s (3 x 560 ms) continuous complex waveform
        val totalSamples = LiveDictationCoordinator.CHUNK_SAMPLES_560MS * 3
        val fullAudio = FloatArray(totalSamples) { i ->
            (0.25 * sin(2.0 * PI * 440.0 * i / StreamingMelExtractor.SAMPLE_RATE) +
                0.15 * sin(2.0 * PI * 1_100.0 * i / StreamingMelExtractor.SAMPLE_RATE)).toFloat()
        }

        // Single-pass batch extraction
        val batch = StreamingMelExtractor().acceptSamples(fullAudio)

        // Multi-chunk streaming extraction (three 560 ms chunks)
        val streamExtractor = StreamingMelExtractor()
        val c1 = streamExtractor.acceptSamples(fullAudio.copyOfRange(0, LiveDictationCoordinator.CHUNK_SAMPLES_560MS))
        val c2 = streamExtractor.acceptSamples(fullAudio.copyOfRange(LiveDictationCoordinator.CHUNK_SAMPLES_560MS, LiveDictationCoordinator.CHUNK_SAMPLES_560MS * 2))
        val c3 = streamExtractor.acceptSamples(fullAudio.copyOfRange(LiveDictationCoordinator.CHUNK_SAMPLES_560MS * 2, totalSamples))

        assertEquals(batch.frameCount, c1.frameCount + c2.frameCount + c3.frameCount)
        val stitched = FloatArray(batch.frameMajor.size)
        System.arraycopy(c1.frameMajor, 0, stitched, 0, c1.frameMajor.size)
        System.arraycopy(c2.frameMajor, 0, stitched, c1.frameMajor.size, c2.frameMajor.size)
        System.arraycopy(c3.frameMajor, 0, stitched, c1.frameMajor.size + c2.frameMajor.size, c3.frameMajor.size)

        for (i in batch.frameMajor.indices) {
            assertEquals("Frame mismatch at flat index $i", batch.frameMajor[i], stitched[i], 1e-5f)
        }

        // Verify [T, 128] -> [128, T] transpose identity
        val cf = c2.toChannelFirst()
        assertEquals(c2.frameMajor.size, cf.size)
        for (t in 0 until c2.frameCount) {
            for (m in 0 until StreamingMelExtractor.NUM_MEL_BINS) {
                assertEquals(
                    c2.frameMajor[t * StreamingMelExtractor.NUM_MEL_BINS + m],
                    cf[m * c2.frameCount + t],
                    0f,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. NemotronStreamingAsrEngine: PromptTable, FixedMelChunker, IO Validation
    // -------------------------------------------------------------------------

    @Test
    fun promptTableParsesMetadataAndFailsFastOnMissingLanguage() {
        val meta = mapOf(
            "auto_prompt_id" to "101",
            "prompt_dictionary" to """{"en-US": 12, "pl-PL": 47, "de-DE": 19}""",
        )
        val table = NemotronStreamingAsrEngine.PromptTable.fromMetadata(meta)
        assertEquals(101L, table.resolveOrThrow(LiveLanguageHint.AUTO))
        assertEquals(47L, table.resolveOrThrow(LiveLanguageHint.POLISH))
        assertEquals(12L, table.resolveOrThrow(LiveLanguageHint.ENGLISH))

        // Missing language must fail fast (never silently default to 0)
        val emptyTable = NemotronStreamingAsrEngine.PromptTable.fromMetadata(emptyMap())
        var threwAuto = false
        try {
            emptyTable.resolveOrThrow(LiveLanguageHint.AUTO)
        } catch (_: IOException) {
            threwAuto = true
        }
        assertTrue("Missing auto_prompt_id must fail fast", threwAuto)

        var threwPl = false
        try {
            emptyTable.resolveOrThrow(LiveLanguageHint.POLISH)
        } catch (_: IOException) {
            threwPl = true
        }
        assertTrue("Missing pl-PL in prompt_dictionary must fail fast", threwPl)
    }

    @Test
    fun fixedMelChunkerEnforcesExact56FrameSlicesAcrossFirstThrottledAndTailChunks() {
        val chunker = NemotronStreamingAsrEngine.FixedMelChunker(chunkFrames = 56, melBins = 4)

        // First chunk: 54 frames (< 56) -> buffered, 0 slices emitted
        val first54 = StreamingMelExtractor.MelChunk(FloatArray(54 * 4) { 1f }, 54)
        assertEquals(0, chunker.push(first54).size)
        assertEquals(54, chunker.bufferedFrames())

        // Throttled chunk: 112 frames -> 54 + 112 = 166 -> emits 2 exact 56-frame slices, 54 remain
        val throttled112 = StreamingMelExtractor.MelChunk(FloatArray(112 * 4) { 2f }, 112)
        val slices = chunker.push(throttled112)
        assertEquals(2, slices.size)
        assertEquals(56 * 4, slices[0].size)
        assertEquals(56 * 4, slices[1].size)
        assertEquals(54, chunker.bufferedFrames())

        // Flush tail -> single zero-padded exact 56-frame slice
        val tail = chunker.flushPadded()
        assertNotNull(tail)
        assertEquals(56 * 4, tail!!.size)
        assertEquals(2f, tail[53 * 4], 0f)
        assertEquals(0f, tail[54 * 4], 0f)
        assertEquals(0f, tail[55 * 4], 0f)
        assertEquals(0, chunker.bufferedFrames())
    }

    @Test
    fun validateIoNamesAcceptsUpstreamSherpaSchemaAndFailsFastOnMissingCacheOutput() {
        val valid = NemotronStreamingAsrEngine.validateIoNames(
            encInputs = setOf("audio_signal", "length", "cache_last_channel", "cache_last_time", "cache_last_channel_len", "prompt_index"),
            encOutputs = setOf(
                "outputs",
                "encoded_lengths",
                "cache_last_channel_next",
                "cache_last_time_next",
                "cache_last_channel_next_len",
            ),
            decInputs = setOf("targets", "target_length", "states.1", "states.2"),
            decOutputs = setOf("outputs", "prednet_lengths", "states_next.1", "states_next.2"),
            joinInputs = setOf("encoder_outputs", "decoder_outputs"),
            joinOutputs = setOf("outputs"),
        )
        assertEquals("prompt_index", valid.encInPrompt)
        assertEquals("cache_last_channel_next", valid.encOutCacheCh)
        assertEquals("cache_last_channel_next_len", valid.encOutCacheLen)

        val cfg = NemotronStreamingAsrFactory.parseEncoderConfig(
            mapOf(
                "window_size" to "65",
                "chunk_shift" to "56",
                "cache_last_channel_dim1" to "24",
                "cache_last_channel_dim2" to "56",
                "cache_last_channel_dim3" to "1024",
                "cache_last_time_dim1" to "24",
                "cache_last_time_dim2" to "1024",
                "cache_last_time_dim3" to "8",
                "pred_rnn_layers" to "2",
                "pred_hidden" to "640",
                "subsampling_factor" to "8",
            ),
        )
        assertEquals(56, cfg.chunkMelFrames)
        assertEquals(9, cfg.preEncodeCacheFrames)
        assertEquals(24, cfg.cacheChannelDim1)
        assertEquals(56, cfg.cacheChannelDim2)
        assertEquals(1024, cfg.cacheChannelDim3)
        assertEquals(8, cfg.cacheTimeDim3)

        var threw = false
        try {
            NemotronStreamingAsrEngine.validateIoNames(
                encInputs = setOf("audio_signal", "cache_last_channel", "cache_last_time", "cache_last_channel_len"),
                encOutputs = setOf("outputs"), // missing cache outputs!
                decInputs = setOf("targets", "states.1", "states.2"),
                decOutputs = setOf("outputs", "states_next.1", "states_next.2"),
                joinInputs = setOf("encoder_outputs", "decoder_outputs"),
                joinOutputs = setOf("outputs"),
            )
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Missing encoder cache outputs must fail fast", threw)
    }

    @Test
    fun validateIoNamesAcceptsQuantizedDecoderSchemaAndRejectsMissingState() {
        // Real on-device sherpa-onnx quantized Nemotron 3.5 decoder schema (onnx::Slice_3 / states / 162)
        val realExport = NemotronStreamingAsrEngine.validateIoNames(
            encInputs = setOf(
                "audio_signal",
                "length",
                "cache_last_channel",
                "cache_last_time",
                "cache_last_channel_len",
                "prompt_index",
            ),
            encOutputs = setOf(
                "outputs",
                "encoded_lengths",
                "cache_last_channel_next",
                "cache_last_time_next",
                "cache_last_channel_next_len",
            ),
            decInputs = setOf("targets", "target_length", "states.1", "onnx::Slice_3"),
            decOutputs = setOf("outputs", "prednet_lengths", "states", "162"),
            joinInputs = setOf("encoder_outputs", "decoder_outputs"),
            joinOutputs = setOf("outputs"),
        )
        assertEquals("states.1", realExport.decInState0)
        assertEquals("onnx::Slice_3", realExport.decInState1)
        assertEquals("outputs", realExport.decOut)
        assertEquals("states", realExport.decOutState0)
        assertEquals("162", realExport.decOutState1)

        var missingDecStateThrew = false
        try {
            NemotronStreamingAsrEngine.validateIoNames(
                encInputs = setOf(
                    "audio_signal",
                    "length",
                    "cache_last_channel",
                    "cache_last_time",
                    "cache_last_channel_len",
                ),
                encOutputs = setOf(
                    "outputs",
                    "cache_last_channel_next",
                    "cache_last_time_next",
                    "cache_last_channel_next_len",
                ),
                decInputs = setOf("targets", "target_len", "states.1"),
                decOutputs = setOf("outputs", "prednet_lengths", "states", "162"),
                joinInputs = setOf("encoder_outputs", "decoder_outputs"),
                joinOutputs = setOf("outputs"),
            )
        } catch (_: IOException) {
            missingDecStateThrew = true
        }
        assertTrue("Missing decoder state1 input must fail fast even with target_len", missingDecStateThrew)
    }

    @Test
    fun languageTagRegexMatchesRegionTagsAndRejectsSpecialTokens() {
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<pl-PL>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<en-US>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<ja-JP>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<bg-BG>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<es-419>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<zh-Hans-CN>"))
        assertTrue(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<en_US>"))
        assertFalse(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<blk>"))
        assertFalse(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<unk>"))
        assertFalse(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<pad>"))
        assertFalse(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("hello"))
        assertFalse(NemotronStreamingAsrEngine.LANGUAGE_TAG_REGEX.matches("<123>"))
    }

    // -------------------------------------------------------------------------
    // 4. Manifests & VerifiedOnnxPackStore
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
    // 5. NemotronStreamingDiarizer: Exact Probs<->Embeds Pairing & Cross-Chunk Hysteresis
    // -------------------------------------------------------------------------

    @Test
    fun speakerCacheManagerEvictsFifoFramesWithTheirOwnOriginalProbabilities() {
        val constants = NemotronStreamingDiarizer.Constants(
            hiddenSize = 2,
            numSpeakers = 2,
            speakerCacheLength = 8,
            fifoLength = 2,
        )
        val cache = NemotronStreamingDiarizer.SpeakerCacheManager(constants)

        // Chunk 1 (2 frames -> fills FIFO): embeds tagged 100f/101f, speaker 0 prob = 0.91f
        cache.update(
            chunkEmbeds = floatArrayOf(100f, 100f, 101f, 101f),
            chunkProbs = floatArrayOf(0.91f, 0.05f, 0.92f, 0.04f),
            numChunkFrames = 2,
        )
        assertEquals(0, cache.numCacheFrames)
        assertEquals(2, cache.numFifoFrames)

        // Chunk 2 (2 frames -> evicts Chunk 1 into spkcache!): embeds tagged 200f/201f, speaker 1 prob = 0.88f
        cache.update(
            chunkEmbeds = floatArrayOf(200f, 200f, 201f, 201f),
            chunkProbs = floatArrayOf(0.02f, 0.88f, 0.03f, 0.89f),
            numChunkFrames = 2,
        )
        assertEquals(2, cache.numCacheFrames)
        assertEquals(2, cache.numFifoFrames)

        // Evicted frames in spkcache MUST be Chunk 1's embeds (100f, 101f) paired with Chunk 1's OWN probs (0.91f, 0.92f)!
        val cachedEmbeds = cache.cacheEmbedsSnapshot()
        val cachedProbs = cache.cacheProbsSnapshot()
        assertEquals(100f, cachedEmbeds[0], 0f)
        assertEquals(101f, cachedEmbeds[2], 0f)
        assertEquals(0.91f, cachedProbs[0], 1e-5f)
        assertEquals(0.05f, cachedProbs[1], 1e-5f)
        assertEquals(0.92f, cachedProbs[2], 1e-5f)
        assertEquals(0.04f, cachedProbs[3], 1e-5f)
    }

    @Test
    fun streamingHysteresisDecoderCarriesActiveSpeakerAcrossChunkBoundary() {
        val decoder = NemotronStreamingDiarizer.StreamingHysteresisDecoder(numSpeakers = 2)

        // Chunk 1 (0..500 ms): Speaker 1 activates strongly at 0.85
        val probs1 = FloatArray(50 * 2) { 0.05f }
        for (f in 10 until 50) probs1[f * 2 + 0] = 0.85f
        val segs1 = decoder.acceptProbs(probs1, 50, startTimeMs = 0L)
        assertEquals(1, segs1.size)
        assertEquals(100L, segs1[0].startMs)
        assertEquals(500L, segs1[0].endMs)

        // Chunk 2 (500..1000 ms): Speaker 1 dips to 0.42 (between 0.35 offset and 0.50 onset!) until 800 ms, then drops to 0.10
        val probs2 = FloatArray(50 * 2) { 0.05f }
        for (f in 0 until 30) probs2[f * 2 + 0] = 0.42f
        val segs2 = decoder.acceptProbs(probs2, 50, startTimeMs = 500L)
        assertEquals("Speaker staying in [0.35, 0.50) across boundary must stay continuous", 1, segs2.size)
        assertEquals(100L, segs2[0].startMs)
        assertEquals(800L, segs2[0].endMs)
    }

    @Test
    fun parseConstantsNpzStrictThrowsOnMissingFile() {
        var threw = false
        try {
            NemotronStreamingDiarizer.parseConstantsNpzStrict(File(tempFolder.root, "missing_constants.npz"))
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Missing constants.npz must throw IOException", threw)
    }

    // -------------------------------------------------------------------------
    // 6. LiveDictationCoordinator.LiveCaptionSynchronizer (Incremental & Immutable)
    // -------------------------------------------------------------------------

    @Test
    fun liveCaptionSynchronizerFreezesCommittedTurnsImmutablyAndFinalizesAll() {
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

        // Step 2: Speaker 1 finishes sentence with period -> freezes permanently!
        val snap2 = sync.ingest(
            newWords = listOf(TimedWord("dzisiaj.", 950L, 1_400L)),
            newSegments = listOf(DiarizationSegment("speaker_1", 1_000L, 1_500L)),
            streamCursorMs = 1_680L,
        )
        assertEquals(1, snap2.committedTurns.size)
        assertNull(snap2.tentativeTurn)
        assertEquals("speaker_1", snap2.committedTurns[0].speakerId)

        // Step 3: Even if a late conflicting segment arrives for 0..1500ms, the frozen turn stays speaker_1!
        val snap3 = sync.ingest(
            newWords = listOf(TimedWord("Hej", 2_000L, 2_400L)),
            newSegments = listOf(
                DiarizationSegment("speaker_2", 0L, 1_500L),
                DiarizationSegment("speaker_2", 1_900L, 2_500L),
            ),
            streamCursorMs = 2_600L,
        )
        assertEquals(1, snap3.committedTurns.size)
        assertEquals("Frozen committed turn must never retroactively flip speaker", "speaker_1", snap3.committedTurns[0].speakerId)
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
