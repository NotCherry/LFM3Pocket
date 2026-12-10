package com.notcherry.lfm3pocket.dictation

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Snapshot pushed to the Dictation recording UI on every 560 ms live streaming step.
 *
 * Separates finalized speaker bubbles ([committedTurns]) from the active 0–1.2 s live
 * hypothesis tail ([tentativeTurn]) so captions feel instant (~500 ms) without jarring
 * speaker flicker.
 */
data class LiveTranscriptSnapshot(
    val committedTurns: List<AlignedTurn> = emptyList(),
    val tentativeTurn: AlignedTurn? = null,
    val detectedSpeakerCount: Int = 0,
    val thermalMode: ThermalExecutionMode = ThermalExecutionMode.NORMAL,
    val notice: String? = null,
) {
    val hasText: Boolean get() = committedTurns.isNotEmpty() || tentativeTurn != null

    fun allTurns(): List<AlignedTurn> =
        if (tentativeTurn != null) committedTurns + tentativeTurn else committedTurns
}

/**
 * Orchestrates Wave 2 real-time live multi-speaker transcription while recording:
 * - Reads 560 ms chunks (`8,960` samples) from [StreamingAudioRingBuffer] on a dedicated
 *   `hanami-dictation-live` thread (never touches `ModelRuntime.worker()`).
 * - Runs Wave 1 DSP (`StreamingHighPassFilter` + `StreamingRmsLeveler`) + shared 128-bin
 *   [StreamingMelExtractor] **once** per chunk.
 * - Feeds [NemotronStreamingAsrEngine] (`pl-PL` + 39 locales) and [NemotronStreamingDiarizer]
 *   (8-speaker live Sortformer) concurrently, governed by [ThermalThrottleController].
 * - Fuses live words & 8-speaker segments via [LiveCaptionSynchronizer] and closes all ONNX
 *   sessions cleanly on [stopAndFinalize].
 */
class LiveDictationCoordinator(
    private val context: Context,
) {
    companion object {
        private const val TAG = "LiveDictationCoord"
        const val CHUNK_SAMPLES_560MS = 8_960 // 560 ms @ 16 kHz
        const val COMMIT_LAG_MS = 1_200L
        const val MIN_LIVE_TOTAL_RAM_BYTES = 5L * 1024L * 1024L * 1024L // 5 GB floor for concurrent live engines

        fun hasEnoughRamForLiveMode(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return true
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return !info.lowMemory && info.totalMem >= MIN_LIVE_TOTAL_RAM_BYTES
        }
    }

    /**
     * Pure-Kotlin synchronizer fusing streaming [TimedWord]s and live [DiarizationSegment]s into
     * finalized [LiveTranscriptSnapshot.committedTurns] and a live [LiveTranscriptSnapshot.tentativeTurn].
     */
    internal class LiveCaptionSynchronizer(
        private val commitLagMs: Long = COMMIT_LAG_MS,
    ) {
        private val allWords = ArrayList<TimedWord>()
        private val allSegments = ArrayList<DiarizationSegment>()

        fun reset() {
            allWords.clear()
            allSegments.clear()
        }

        fun ingest(
            newWords: List<TimedWord>,
            newSegments: List<DiarizationSegment>,
            streamCursorMs: Long,
            thermalMode: ThermalExecutionMode = ThermalExecutionMode.NORMAL,
            notice: String? = null,
            finalizeAll: Boolean = false,
        ): LiveTranscriptSnapshot {
            if (newWords.isNotEmpty()) allWords.addAll(newWords)
            if (newSegments.isNotEmpty()) allSegments.addAll(newSegments)
            if (allWords.isEmpty()) {
                return LiveTranscriptSnapshot(thermalMode = thermalMode, notice = notice)
            }

            val effectiveSegments = if (allSegments.isEmpty()) {
                val end = maxOf(streamCursorMs, allWords.maxOf { it.endMs }).coerceAtLeast(1L)
                listOf(DiarizationSegment("speaker_1", 0L, end))
            } else {
                allSegments
            }

            val aligned = OfflineSttDictationEngine.resolveUnknownSpeakers(
                turns = TranscriptAligner.align(words = allWords, segments = effectiveSegments),
                diarizationSegments = effectiveSegments,
            )
            val speakers = aligned.map { it.speakerId }.distinct().size
            if (finalizeAll || aligned.isEmpty()) {
                return LiveTranscriptSnapshot(
                    committedTurns = aligned.map { it.copy(isProvisional = false) },
                    tentativeTurn = null,
                    detectedSpeakerCount = speakers,
                    thermalMode = thermalMode,
                    notice = notice,
                )
            }

            val cutoffMs = (streamCursorMs - commitLagMs).coerceAtLeast(0L)
            val last = aligned.last()
            val lastIsTentative = last.endMs > cutoffMs && !endsWithSentencePunctuation(last.text)
            return if (lastIsTentative) {
                LiveTranscriptSnapshot(
                    committedTurns = aligned.dropLast(1).map { it.copy(isProvisional = false) },
                    tentativeTurn = last.copy(isProvisional = true),
                    detectedSpeakerCount = speakers,
                    thermalMode = thermalMode,
                    notice = notice,
                )
            } else {
                LiveTranscriptSnapshot(
                    committedTurns = aligned.map { it.copy(isProvisional = false) },
                    tentativeTurn = null,
                    detectedSpeakerCount = speakers,
                    thermalMode = thermalMode,
                    notice = notice,
                )
            }
        }

        private fun endsWithSentencePunctuation(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.last() in ".?!"
        }
    }

    val ringBuffer = StreamingAudioRingBuffer()
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lastSnapshot: LiveTranscriptSnapshot = LiveTranscriptSnapshot()

    fun isRunning(): Boolean = running.get()

    /**
     * Starts live streaming ASR (+ live 8-speaker diarization if installed) on a dedicated
     * `hanami-dictation-live` thread. Returns `false` if models are missing or device RAM is too low.
     */
    fun start(
        languageHint: LiveLanguageHint,
        onSnapshot: (LiveTranscriptSnapshot) -> Unit,
    ): Boolean {
        val asrStore = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        if (!asrStore.isReady() || !hasEnoughRamForLiveMode(context)) return false
        if (!running.compareAndSet(false, true)) return false

        cancelled.set(false)
        ringBuffer.reset()
        lastSnapshot = LiveTranscriptSnapshot()

        val diarStore = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
        val thread = Thread({
            val hpf = DictationAudioPreprocessor.StreamingHighPassFilter()
            val leveler = DictationAudioPreprocessor.StreamingRmsLeveler()
            val mel = StreamingMelExtractor()
            val sync = LiveCaptionSynchronizer()
            val thermal = ThermalThrottleController(context) { /* polled via currentMode on each chunk */ }
            var asrEngine: NemotronStreamingAsrEngine? = null
            var diarEngine: NemotronStreamingDiarizer? = null
            var streamCursorMs = 0L

            try {
                thermal.start()
                asrEngine = NemotronStreamingAsrEngine.open(context, asrStore)
                if (diarStore.isReady()) {
                    try {
                        diarEngine = NemotronStreamingDiarizer.open(diarStore)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Live diarizer unavailable; continuing with live ASR only", t)
                        diarEngine = null
                    }
                }

                val chunkBuf = FloatArray(CHUNK_SAMPLES_560MS)
                while (!cancelled.get()) {
                    val mode = thermal.currentMode
                    if (mode == ThermalExecutionMode.RECORD_ONLY) {
                        // Critical thermal state: free live ONNX sessions immediately, keep raw WAV recording
                        try { diarEngine?.close() } catch (_: Throwable) {}
                        diarEngine = null
                        try { asrEngine?.close() } catch (_: Throwable) {}
                        asrEngine = null
                        val snap = sync.ingest(emptyList(), emptyList(), streamCursorMs, mode, notice = "thermal_record_only")
                        lastSnapshot = snap
                        onSnapshot(snap)
                        break
                    }

                    val targetSamples = if (mode == ThermalExecutionMode.THROTTLED) {
                        CHUNK_SAMPLES_560MS * 2
                    } else {
                        CHUNK_SAMPLES_560MS
                    }
                    if (ringBuffer.availableToRead() < targetSamples) {
                        if (ringBuffer.isClosed()) break
                        try { Thread.sleep(30L) } catch (_: InterruptedException) { break }
                        continue
                    }

                    val readBuf = if (targetSamples == chunkBuf.size) chunkBuf else FloatArray(targetSamples)
                    val got = ringBuffer.pop(readBuf, targetSamples)
                    if (got <= 0) continue
                    val raw = if (got == readBuf.size) readBuf else readBuf.copyOf(got)

                    // Wave 1 DSP + Shared 128-bin Log-Mel computed ONCE for both ASR and Diarizer
                    val conditioned = leveler.process(hpf.process(raw))
                    val melChunk = mel.acceptSamples(conditioned)
                    streamCursorMs += (got.toLong() * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                    if (melChunk.frameCount <= 0) continue

                    val words = asrEngine?.acceptMelChunk(melChunk, languageHint, cancelled).orEmpty()
                    val segs = if (mode.runLiveEmbeddings && diarEngine != null) {
                        diarEngine.acceptMelChunk(melChunk, cancelled)
                    } else {
                        emptyList()
                    }
                    val snap = sync.ingest(words, segs, streamCursorMs, mode)
                    lastSnapshot = snap
                    onSnapshot(snap)
                }

                // Finalize any trailing audio & unfinished word when recording stops cleanly
                if (!cancelled.get() && asrEngine != null) {
                    val tailAvail = ringBuffer.availableToRead()
                    if (tailAvail > 0) {
                        val tail = FloatArray(tailAvail)
                        val got = ringBuffer.pop(tail, tailAvail)
                        if (got > 0) {
                            val conditioned = leveler.process(hpf.process(tail.copyOf(got)))
                            val melChunk = mel.acceptSamples(conditioned)
                            streamCursorMs += (got.toLong() * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                            if (melChunk.frameCount > 0) {
                                val tailWords = asrEngine.acceptMelChunk(melChunk, languageHint, cancelled)
                                val tailSegs = diarEngine?.acceptMelChunk(melChunk, cancelled).orEmpty()
                                sync.ingest(tailWords, tailSegs, streamCursorMs)
                            }
                        }
                    }
                    val flushed = asrEngine.flush()
                    val finalSnap = sync.ingest(flushed, emptyList(), streamCursorMs, finalizeAll = true)
                    lastSnapshot = finalSnap
                    onSnapshot(finalSnap)
                }
            } catch (oom: OutOfMemoryError) {
                Log.w(TAG, "Live dictation ran out of memory; raw WAV recording preserved", oom)
                val snap = lastSnapshot.copy(notice = "live_oom")
                lastSnapshot = snap
                onSnapshot(snap)
            } catch (e: Exception) {
                Log.w(TAG, "Live dictation error; raw WAV recording preserved", e)
                val snap = lastSnapshot.copy(notice = e.message)
                lastSnapshot = snap
                onSnapshot(snap)
            } finally {
                try { thermal.close() } catch (_: Throwable) {}
                try { diarEngine?.close() } catch (_: Throwable) {}
                try { asrEngine?.close() } catch (_: Throwable) {}
                running.set(false)
            }
        }, "hanami-dictation-live")
        workerThread = thread
        thread.start()
        return true
    }

    /** Signals end-of-stream, waits briefly for final flush, and returns the finalized snapshot. */
    fun stopAndFinalize(discard: Boolean = false): LiveTranscriptSnapshot {
        if (discard) cancelled.set(true)
        ringBuffer.markClosed()
        val t = workerThread
        workerThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(3_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        running.set(false)
        return lastSnapshot
    }
}
