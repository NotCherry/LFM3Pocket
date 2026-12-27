package com.notcherry.lfm3pocket

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.notcherry.lfm3pocket.dictation.DictationAsrChoice
import com.notcherry.lfm3pocket.dictation.DictationAudioImporter
import com.notcherry.lfm3pocket.dictation.DictationAudioPreprocessor
import com.notcherry.lfm3pocket.dictation.DictationAudioRecorder
import com.notcherry.lfm3pocket.dictation.DictationRecommendedPack
import com.notcherry.lfm3pocket.dictation.DictationSessionController
import com.notcherry.lfm3pocket.dictation.LiveDictationCoordinator
import com.notcherry.lfm3pocket.dictation.LiveLanguageHint
import com.notcherry.lfm3pocket.dictation.LiveNotice
import com.notcherry.lfm3pocket.dictation.NemotronOfflineFallback
import com.notcherry.lfm3pocket.dictation.NemotronStreamingAsrManifest
import com.notcherry.lfm3pocket.dictation.NemotronStreamingDiarizer
import com.notcherry.lfm3pocket.dictation.NemotronStreamingDiarizerManifest
import com.notcherry.lfm3pocket.dictation.NeuralSpeakerDiarizer
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine
import com.notcherry.lfm3pocket.dictation.OfflineTranscribeOutcome
import com.notcherry.lfm3pocket.dictation.OfflineTranscribeRequest
import com.notcherry.lfm3pocket.dictation.ParakeetTdtOnnxEngine
import com.notcherry.lfm3pocket.dictation.ParakeetTdtV3Store
import com.notcherry.lfm3pocket.dictation.SpeakerDiarizationStore
import com.notcherry.lfm3pocket.dictation.StreamingMelExtractor
import com.notcherry.lfm3pocket.dictation.VerifiedOnnxPackStore
import com.notcherry.lfm3pocket.dictation.WavWaveformAndSegmentEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end on-device Dictation probe covering real ONNX weights, real speech audio
 * (Polish + English + 2-speaker), live streaming ASR + diarization, offline fallback,
 * Parakeet TDT v3, pyannote+CAM++ diarization, SAF/MP4 import, and Room persistence.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DictationEndToEndDeviceProbeTest {

    companion object {
        private const val TAG = "DictationE2E"
        private const val FIXTURE_DIR = "dictation_e2e"
        private const val SAMPLE_RATE = 16_000
    }

    private lateinit var context: Context
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        fixturesDir = File(context.cacheDir, FIXTURE_DIR)
    }

    private fun fixture(name: String): File {
        val f = File(fixturesDir, name)
        assumeTrue("Missing staged audio fixture ${f.absolutePath}", f.isFile && f.length() > 1000L)
        return f
    }

    private fun readPcm16FromWav(file: File): ShortArray {
        FileInputStream(file).use { fis ->
            val all = fis.readBytes()
            require(all.size > 44 && String(all, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(all, 8, 4, Charsets.US_ASCII) == "WAVE") {
                "Invalid WAV header in ${file.name}"
            }
            var dataOffset = 44
            var pos = 12
            while (pos + 8 <= all.size) {
                val id = String(all, pos, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(all, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (id == "data") {
                    dataOffset = pos + 8
                    break
                }
                if (size < 0) break
                pos += 8 + size + (size and 1)
            }
            val payloadLen = (all.size - dataOffset).coerceAtLeast(0)
            val sampleCount = payloadLen / 2
            val out = ShortArray(sampleCount)
            ByteBuffer.wrap(all, dataOffset, sampleCount * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
                .get(out)
            return out
        }
    }

    private fun dumpOnnxFile(label: String, file: File) {
        if (!file.isFile) {
            Log.w(TAG, "ONNX MISSING [$label]: ${file.absolutePath}")
            return
        }
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        try {
            env.createSession(file.absolutePath, opts).use { session ->
                Log.i(TAG, "=== ONNX [$label] ${file.name} (${file.length() / (1024 * 1024)} MB) ===")
                session.inputInfo.forEach { (name, info) ->
                    val ti = info.info as? TensorInfo
                    Log.i(TAG, "  IN  $name: type=${ti?.type} shape=${ti?.shape?.contentToString()}")
                }
                session.outputInfo.forEach { (name, info) ->
                    val ti = info.info as? TensorInfo
                    Log.i(TAG, "  OUT $name: type=${ti?.type} shape=${ti?.shape?.contentToString()}")
                }
                val meta = session.metadata.customMetadata
                Log.i(TAG, "  META (${meta.size} keys): producer=${session.metadata.producerName} domain=${session.metadata.domain}")
                meta.toSortedMap().forEach { (k, v) ->
                    val preview = if (v.length > 260) v.take(260) + "...(len=${v.length})" else v
                    Log.i(TAG, "    $k = $preview")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "ONNX DUMP FAILED [$label] ${file.name}", t)
            throw t
        } finally {
            try { opts.close() } catch (_: Throwable) {}
        }
    }

    private fun ensurePack(name: String, isReady: () -> Boolean, download: (AtomicBoolean) -> Unit) {
        if (isReady()) {
            Log.i(TAG, "PACK READY: $name")
            return
        }
        val allowDownload = InstrumentationRegistry.getArguments().getString("downloadPacks") == "true"
        assumeTrue("Pack $name not cached; pass -e downloadPacks true to download", allowDownload)
        Log.i(TAG, "PACK DOWNLOADING: $name ...")
        val t0 = System.currentTimeMillis()
        download(AtomicBoolean(false))
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("Pack $name not ready after download", isReady())
        Log.i(TAG, "PACK DOWNLOADED: $name in ${elapsed}ms")
    }

    @Test
    fun probe01_ensurePacksAndDumpOnnxMetadata() {
        val nemAsr = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        val nemDiar = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
        val parakeet = ParakeetTdtV3Store(context)
        val diar = SpeakerDiarizationStore(context)

        ensurePack("nemotron_live_asr", { nemAsr.isReady() }) { cancel ->
            var lastPct = -10
            nemAsr.downloadAll(cancel) { got, total, f ->
                val pct = if (total > 0) ((got * 100) / total).toInt() else 0
                if (pct >= lastPct + 20) {
                    lastPct = pct
                    Log.i(TAG, "  nemotron_live_asr $f: $pct% ($got/$total)")
                }
            }
        }
        ensurePack("nemotron_live_diar", { nemDiar.isReady() }) { cancel ->
            nemDiar.downloadAll(cancel) { got, total, f ->
                if (got == total) Log.i(TAG, "  nemotron_live_diar $f: done ($total)")
            }
        }
        ensurePack("diarization_v1", { diar.isReady() }) { cancel ->
            diar.downloadAll(cancel) { got, total, f ->
                if (got == total) Log.i(TAG, "  diarization_v1 $f: done ($total)")
            }
        }
        ensurePack("parakeet_tdt_v3", { parakeet.isReady() }) { cancel ->
            var lastPct = -10
            parakeet.downloadAll(cancel) { got, total, f ->
                val pct = if (total > 0) ((got * 100) / total).toInt() else 0
                if (pct >= lastPct + 20) {
                    lastPct = pct
                    Log.i(TAG, "  parakeet_tdt_v3 $f: $pct% ($got/$total)")
                }
            }
        }

        dumpOnnxFile("nemotron_asr_enc", nemAsr.fileFor(NemotronStreamingAsrManifest.ENCODER.fileName))
        dumpOnnxFile("nemotron_asr_dec", nemAsr.fileFor(NemotronStreamingAsrManifest.DECODER.fileName))
        dumpOnnxFile("nemotron_asr_join", nemAsr.fileFor(NemotronStreamingAsrManifest.JOINER.fileName))
        dumpOnnxFile("nemotron_diar", nemDiar.fileFor(NemotronStreamingDiarizerManifest.MODEL.fileName))
        dumpOnnxFile("pyannote_seg", diar.segmentationFile())
        dumpOnnxFile("cam_plus_emb", diar.embeddingFile())
        dumpOnnxFile("parakeet_enc", parakeet.encoderFile())
        dumpOnnxFile("parakeet_dec", parakeet.decoderFile())
        dumpOnnxFile("parakeet_join", parakeet.joinerFile())
    }

    @Test
    fun probe02_nemotronLiveAsrAndCoordinator() {
        val nemAsr = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        assumeTrue("Nemotron Live ASR pack not ready", nemAsr.isReady())

        val cases = listOf(
            Triple("polish_real.wav", LiveLanguageHint.AUTO, "PL_AUTO"),
            Triple("polish_real.wav", LiveLanguageHint.POLISH, "PL_PL"),
            Triple("en0_16k.wav", LiveLanguageHint.ENGLISH, "EN_EN"),
            Triple("two_speaker.wav", LiveLanguageHint.AUTO, "2SPK_AUTO"),
        )
        val failures = mutableListOf<String>()
        for ((wavName, lang, label) in cases) {
            val wav = fixture(wavName)
            val pcm = readPcm16FromWav(wav)
            val durMs = (pcm.size.toLong() * 1000L) / SAMPLE_RATE
            val coord = LiveDictationCoordinator(context)
            val notices = mutableListOf<LiveNotice>()
            val started = coord.start(lang) { snap ->
                synchronized(notices) {
                    if (snap.notice != LiveNotice.NONE && snap.notice !in notices) {
                        notices.add(snap.notice)
                    }
                }
            }
            if (!started) {
                failures.add("LIVE[$label] start() returned false")
                continue
            }
            val t0 = System.currentTimeMillis()
            var finalized = false
            val result = try {
                // Feed realistic 100 ms mic chunks (1600 samples) at real-time cadence
                val chunk = 1_600
                var off = 0
                while (off < pcm.size) {
                    val end = minOf(off + chunk, pcm.size)
                    val slice = pcm.copyOfRange(off, end)
                    coord.pushPcm16(slice, slice.size)
                    off = end
                    Thread.sleep(98L)
                }
                finalized = true
                coord.stopAndFinalize(discard = false)
            } finally {
                if (!finalized) coord.stopAndFinalize(discard = true)
            }
            val elapsed = System.currentTimeMillis() - t0
            val text = result.snapshot.allTurns().joinToString(" | ") { "[${it.speakerId}] ${it.text}" }
            Log.i(
                TAG,
                "LIVE[$label] dur=${durMs}ms elapsed=${elapsed}ms clean=${result.isCleanComplete} " +
                    "cursor=${result.streamCursorMs}ms dropped=${result.droppedSamples} timedOut=${result.timedOut} " +
                    "speakers=${result.snapshot.detectedSpeakerCount} notice=${result.snapshot.notice} " +
                    "allNotices=$notices text='$text'",
            )
            if (LiveNotice.RUNTIME_ERROR in notices) failures.add("LIVE[$label] had RUNTIME_ERROR")
            if (result.timedOut) failures.add("LIVE[$label] timed out")
            if (result.droppedSamples != 0L) failures.add("LIVE[$label] dropped=${result.droppedSamples}")
            if (text.isBlank()) failures.add("LIVE[$label] empty transcript")
            if (result.streamCursorMs < (durMs - 2500L).coerceAtLeast(0L)) {
                failures.add("LIVE[$label] cursor=${result.streamCursorMs} < ${durMs - 2500L}")
            }
            if (text.contains("<blk>") || text.contains("<unk>")) {
                failures.add("LIVE[$label] raw special token in '$text'")
            }
        }
        assertTrue("probe02 failures: $failures", failures.isEmpty())
    }

    @Test
    fun probe03_nemotronOfflineFallback() {
        val nemAsr = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        assumeTrue("Nemotron Live ASR pack not ready", nemAsr.isReady())

        for (wavName in listOf("polish_real.wav", "en0_16k.wav")) {
            val wav = fixture(wavName)
            val durMs = ((wav.length() - DictationAudioRecorder.HEADER_BYTES) / 2L) * 1000L / SAMPLE_RATE
            val req = OfflineTranscribeRequest(
                wavFile = wav,
                windows = listOf(0L to durMs),
                defaultSpeakerName = "Speaker 1",
                existingTurns = emptyList(),
                diarization = null,
                diarizationOutcome = null,
                speakerNameFormatter = null,
                diarizationWarning = null,
            )
            val t0 = System.currentTimeMillis()
            val outcome = NemotronOfflineFallback.transcribe(context, req, AtomicBoolean(false))
            val elapsed = System.currentTimeMillis() - t0
            when (outcome) {
                is OfflineTranscribeOutcome.Success -> {
                    val text = outcome.result.turns.joinToString(" ") { it.text }
                    Log.i(TAG, "NEMOTRON_OFFLINE[$wavName] elapsed=${elapsed}ms turns=${outcome.result.turns.size} text='$text'")
                    assertTrue("NEMOTRON_OFFLINE[$wavName] empty text", text.isNotBlank())
                }
                else -> {
                    Log.e(TAG, "NEMOTRON_OFFLINE[$wavName] FAILED: $outcome")
                    throw AssertionError("NEMOTRON_OFFLINE[$wavName] failed: $outcome")
                }
            }
        }
    }

    @Test
    fun probe04_parakeetOfflineAsrAndDiarization() {
        val parakeet = ParakeetTdtV3Store(context)
        val diar = SpeakerDiarizationStore(context)
        assumeTrue("Parakeet TDT v3 pack not ready", parakeet.isReady())

        val failures = mutableListOf<String>()
        for (wavName in listOf("polish_real.wav", "en0_16k.wav", "en1_16k.wav", "two_speaker.wav", "two_speaker_bilingual.wav")) {
            val wav = fixture(wavName)
            val durMs = ((wav.length() - DictationAudioRecorder.HEADER_BYTES) / 2L) * 1000L / SAMPLE_RATE
            val pcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wav, 0L, durMs)
            val t0 = System.currentTimeMillis()
            val words = ParakeetTdtOnnxEngine.open(context, parakeet).use { engine ->
                engine.transcribeChunkWithTimestamps(pcm, 0L, AtomicBoolean(false))
            }
            val elapsed = System.currentTimeMillis() - t0
            val text = words.joinToString(" ") { it.text }
            Log.i(TAG, "PARAKEET[$wavName] dur=${durMs}ms samples=${pcm.size} elapsed=${elapsed}ms words=${words.size} text='$text'")
            if (text.isBlank()) failures.add("PARAKEET[$wavName] empty transcript (dur=${durMs}ms samples=${pcm.size})")
        }

        if (diar.isReady()) {
            val preflight = NeuralSpeakerDiarizer.preflightCheck(context)
            Log.i(TAG, "DIAR_PREFLIGHT=$preflight")
            assertEquals(NeuralSpeakerDiarizer.PreflightResult.Ok, preflight)

            for (wavName in listOf("two_speaker.wav", "two_speaker_bilingual.wav", "polish_real.wav")) {
                val wav = fixture(wavName)
                val t0 = System.currentTimeMillis()
                val res = NeuralSpeakerDiarizer.diarize(
                    wavFile = wav,
                    store = diar,
                    enrolledProfiles = emptyList(),
                    cancelled = AtomicBoolean(false),
                    context = context,
                )
                val elapsed = System.currentTimeMillis() - t0
                val speakers = res.segments.map { it.speakerId }.toSet()
                Log.i(
                    TAG,
                    "PYANNOTE_DIAR[$wavName] elapsed=${elapsed}ms segs=${res.segments.size} " +
                        "speakers=$speakers centroids=${res.centroids.size} " +
                        "detail=${res.segments.take(10).joinToString { "${it.speakerId}@${it.startMs}-${it.endMs}" }}",
                )
                if (res.segments.isEmpty()) failures.add("PYANNOTE_DIAR[$wavName] empty segments")
            }

            // Full offline pipeline: Parakeet TDT v3 + pyannote/CAM++ on 2-speaker English WAV
            val prevChoice = OfflineSttDictationEngine.readChoice(context)
            try {
                OfflineSttDictationEngine.writeChoice(context, DictationAsrChoice.PARAKEET_V3)
                val out = OfflineSttDictationEngine(context).transcribeOffline(
                    wavFile = fixture("two_speaker.wav"),
                    defaultSpeakerName = "Speaker 1",
                )
                if (out is OfflineTranscribeOutcome.Success) {
                    val text = out.result.turns.joinToString(" | ") { "[${it.speakerId}] ${it.text}" }
                    val spks = out.result.turns.map { it.speakerId }.toSet()
                    Log.i(TAG, "FULL_OFFLINE_2SPK: turns=${out.result.turns.size} speakers=$spks text='$text'")
                    if (spks.size < 2 || !text.contains("God") || !text.contains("heaven")) {
                        failures.add("FULL_OFFLINE_2SPK incomplete: speakers=$spks text='$text'")
                    }
                } else {
                    failures.add("FULL_OFFLINE_2SPK failed: $out")
                }
            } finally {
                OfflineSttDictationEngine.writeChoice(context, prevChoice)
            }
        }
        assertTrue("probe04 failures: $failures", failures.isEmpty())
    }

    @Test
    fun probe05_nemotronStreamingDiarizer() {
        val nemDiar = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
        assumeTrue("Nemotron Live Diarizer pack not ready", nemDiar.isReady())

        for (wavName in listOf("two_speaker.wav", "two_speaker_bilingual.wav")) {
            val wav = fixture(wavName)
            val pcmShort = readPcm16FromWav(wav)
            val pcmFloat = FloatArray(pcmShort.size) { pcmShort[it] / 32768f }
            val hpf = DictationAudioPreprocessor.StreamingHighPassFilter()
            val mel = StreamingMelExtractor()
            val allSegs = mutableListOf<String>()
            val t0 = System.currentTimeMillis()
            NemotronStreamingDiarizer.open(nemDiar).use { engine ->
                val chunk = LiveDictationCoordinator.CHUNK_SAMPLES_560MS
                var off = 0
                while (off < pcmFloat.size) {
                    val end = minOf(off + chunk, pcmFloat.size)
                    val slice = pcmFloat.copyOfRange(off, end)
                    hpf.processInPlace(slice)
                    val melChunk = mel.acceptSamples(slice)
                    if (melChunk.frameCount > 0) {
                        engine.acceptMelChunk(melChunk).forEach {
                            allSegs.add("${it.speakerId}@${it.startMs}-${it.endMs}")
                        }
                    }
                    off = end
                }
                engine.flush().forEach {
                    allSegs.add("${it.speakerId}@${it.startMs}-${it.endMs}")
                }
            }
            val elapsed = System.currentTimeMillis() - t0
            val distinctSpeakers = allSegs.map { it.substringBefore('@') }.toSet()
            Log.i(
                TAG,
                "NEMOTRON_DIAR[$wavName] elapsed=${elapsed}ms segs=${allSegs.size} " +
                    "speakers=$distinctSpeakers first=${allSegs.take(4)} last=${allSegs.takeLast(6)}",
            )
            assertTrue("NEMOTRON_DIAR[$wavName] empty segments", allSegs.isNotEmpty())
        }
    }

    @Test
    fun probe06_fullControllerImportAndLifecycle() {
        assumeTrue("Nemotron Live ASR pack not ready", VerifiedOnnxPackStore.forNemotronStreamingAsr(context).isReady())
        val mp4 = fixture("polish_real.mp4")
        val outWav = File(context.cacheDir, "probe_import_${System.currentTimeMillis()}.wav")
        try {
            val imp = DictationAudioImporter.importAudioUri(
                context = context,
                uri = Uri.fromFile(mp4),
                outputWavFile = outWav,
                fallbackTitle = "Probe MP4",
            )
            Log.i(TAG, "IMPORT_MP4: title=${imp.displayTitle} dur=${imp.durationMs}ms samples=${imp.totalSamples} truncated=${imp.truncated}")
            assertTrue("Imported MP4 WAV missing", imp.wavFile.isFile)
            assertTrue("Imported MP4 duration too short: ${imp.durationMs}", imp.durationMs > 5_000L)

            val prevChoice = OfflineSttDictationEngine.readChoice(context)
            try {
                // Test end-to-end controller import + auto-transcribe with Nemotron choice
                OfflineSttDictationEngine.writeChoice(context, DictationAsrChoice.NEMOTRON_LIVE)
                val ctrl = DictationSessionController.get(context)
                ctrl.refreshAsrStatus()
                val importedLatch = CountDownLatch(1)
                val sessionIdRef = AtomicReference<String?>(null)
                ctrl.importAudioFile(Uri.fromFile(mp4)) { id ->
                    sessionIdRef.set(id)
                    importedLatch.countDown()
                }
                assertTrue("Controller import timed out", importedLatch.await(30, TimeUnit.SECONDS))
                val sessionId = sessionIdRef.get()
                assertNotNull("Session ID null", sessionId)
                val savedId = sessionId ?: throw AssertionError("Session ID null")
                try {
                    // Wait for auto-transcription to finish (up to 60 s)
                    val deadline = System.currentTimeMillis() + 60_000L
                    while (System.currentTimeMillis() < deadline) {
                        val st = ctrl.state.value
                        val active = st.activeBundle
                        if (!st.isTranscribing && active != null && active.session.id == savedId &&
                            active.session.status != "RECORDED"
                        ) {
                            break
                        }
                        Thread.sleep(300L)
                    }
                    val finalState = ctrl.state.value
                    val bundle = finalState.activeBundle
                    val text = bundle?.turns?.joinToString(" | ") { "[${it.speakerId}] ${it.text}" }.orEmpty()
                    Log.i(
                        TAG,
                        "CTRL_IMPORT: id=$savedId status=${bundle?.session?.status} " +
                            "turns=${bundle?.turns?.size} diarSummary=${finalState.lastDiarizationSummary} " +
                            "msg=${finalState.statusMessage} text='$text'",
                    )
                    assertTrue("Controller auto-transcribe produced empty turns", bundle != null && bundle.turns.isNotEmpty())
                    assertTrue(
                        "Controller auto-transcribe stayed RECORDED or placeholder: status=${bundle?.session?.status} text='$text'",
                        bundle?.session?.status != "RECORDED" && !text.contains("Segment audio"),
                    )
                } finally {
                    val delLatch = CountDownLatch(1)
                    ctrl.deleteSession(savedId) { delLatch.countDown() }
                    assertTrue("Timed out deleting synthetic test session $savedId", delLatch.await(10, TimeUnit.SECONDS))
                }
            } finally {
                OfflineSttDictationEngine.writeChoice(context, prevChoice)
            }
        } finally {
            outWav.delete()
        }
    }

    @Test
    fun probe07_statusAndDiagnosticsSanity() {
        assumeTrue("Nemotron Live ASR pack not ready", VerifiedOnnxPackStore.forNemotronStreamingAsr(context).isReady())
        val prevChoice = OfflineSttDictationEngine.readChoice(context)
        try {
            OfflineSttDictationEngine.writeChoice(context, DictationAsrChoice.NEMOTRON_LIVE)
            val nemStatus = OfflineSttDictationEngine.inspectStatus(context)
            Log.i(
                TAG,
                "STATUS_NEM: hasReady=${nemStatus.hasReadyBackend} nemReady=${nemStatus.nemotronLiveAsrReady} " +
                    "nemFallback=${nemStatus.nemotronOfflineFallbackActive} parakeetActive=${nemStatus.parakeetV3Active} " +
                    "offlineRes=${nemStatus.offlineResolution} liveRes=${nemStatus.liveResolution} " +
                    "needed=${DictationRecommendedPack.neededDownloadFor("pl", nemStatus)}",
            )
            assertTrue("hasReadyBackend must be true with Nemotron installed", nemStatus.hasReadyBackend)
            assertTrue("nemotronOfflineFallbackActive must be true when NEMOTRON_LIVE selected", nemStatus.nemotronOfflineFallbackActive)

            OfflineSttDictationEngine.writeChoice(context, DictationAsrChoice.AUTO)
            val autoStatus = OfflineSttDictationEngine.inspectStatus(context)
            Log.i(
                TAG,
                "STATUS_AUTO: hasReady=${autoStatus.hasReadyBackend} parakeetActive=${autoStatus.parakeetV3Active} " +
                    "nemFallback=${autoStatus.nemotronOfflineFallbackActive} offlineRes=${autoStatus.offlineResolution} " +
                    "diarReady=${autoStatus.diarizationReady} nemDiarReady=${autoStatus.nemotronLiveDiarReady}",
            )
            assertTrue("hasReadyBackend must be true in AUTO", autoStatus.hasReadyBackend)
        } finally {
            OfflineSttDictationEngine.writeChoice(context, prevChoice)
        }
    }

}
