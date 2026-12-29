@file:Suppress("TooGenericExceptionCaught") // Catch Throwable for safe state.

package com.notcherry.lfm3pocket.dictation

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Typed live-streaming notices mapped to localized UI strings (never raw ORT exception text). */
enum class LiveNotice {
    NONE,
    THERMAL_THROTTLED,
    THERMAL_PAUSED,
    DIARIZER_UNAVAILABLE,
    OUT_OF_MEMORY,
    RUNTIME_ERROR,
}

/**
 * Snapshot pushed to the Dictation recording UI on every 560 ms live streaming step.
 *
 * Separates immutable finalized speaker bubbles ([committedTurns]) from the active 0–1.2 s live
 * hypothesis tail ([tentativeTurn]) so captions feel instant (~500 ms) without speaker flicker.
 */
data class LiveTranscriptSnapshot(
    val committedTurns: List<AlignedTurn> = emptyList(),
    val tentativeTurn: AlignedTurn? = null,
    val detectedSpeakerCount: Int = 0,
    val thermalMode: ThermalExecutionMode = ThermalExecutionMode.NORMAL,
    val notice: LiveNotice = LiveNotice.NONE,
) {
    val hasText: Boolean get() = committedTurns.isNotEmpty() || tentativeTurn != null

    fun allTurns(): List<AlignedTurn> =
        if (tentativeTurn != null) committedTurns + tentativeTurn else committedTurns
}

/**
 * Finalization metadata returned by [LiveDictationCoordinator.stopAndFinalize] so
 * [DictationSessionController] only persists `LIVE_TRANSCRIBED` when the live stream completed
 * cleanly with zero drops, zero errors, and full audio coverage.
 */
data class LiveFinalizeResult(
    val snapshot: LiveTranscriptSnapshot = LiveTranscriptSnapshot(),
    val isCleanComplete: Boolean = false,
    val streamCursorMs: Long = 0L,
    val droppedSamples: Long = 0L,
    val timedOut: Boolean = false,
)

/**
 * Orchestrates Wave 2 real-time live multi-speaker transcription while recording (ADR 0067):
 * - Allocates a fresh [StreamingAudioRingBuffer] and monotonic session token per [start] call so
 *   a finishing worker thread can never collide with a subsequent session or emit stale UI updates.
 * - Runs Wave 1 `StreamingHighPassFilter` (in-place, zero GC churn) + shared 128-bin
 *   [StreamingMelExtractor] **once** per chunk.
 * - Feeds [NemotronStreamingAsrEngine] (exact `chunkMelFrames` slices) and experimental
 *   [NemotronStreamingDiarizer] (keeping diarizer clock synchronized via `skipFrames` during
 *   `THROTTLED` mode or ring-buffer drops).
 * - Fuses words & segments incrementally in `O(N)` total time via [LiveCaptionSynchronizer],
 *   freezing committed turns so they never flicker or recompute across 60-minute sessions.
 */
class LiveDictationCoordinator(
    private val context: Context,
) {
    companion object {
        private const val TAG = "LiveDictationCoord"
        const val CHUNK_SAMPLES_560MS = 8_960 // 560 ms @ 16 kHz
        const val DIARIZER_BACKLOG_SKIP_SAMPLES = CHUNK_SAMPLES_560MS * 3 // 1.68 s backlog cap
        const val FINALIZE_JOIN_TIMEOUT_MS = 8_000L
        const val COMMIT_LAG_MS = 1_200L
        const val MIN_LIVE_TOTAL_RAM_BYTES = 5L * 1024L * 1024L * 1024L // 5 GB floor for concurrent live engines

        internal fun shouldRunLiveDiarizer(
            mode: ThermalExecutionMode,
            hasDiarizer: Boolean,
            backlogSamples: Int,
        ): Boolean = hasDiarizer && mode.runLiveEmbeddings && backlogSamples < DIARIZER_BACKLOG_SKIP_SAMPLES

        fun hasEnoughRamForLiveMode(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return true
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return !info.lowMemory && info.totalMem >= MIN_LIVE_TOTAL_RAM_BYTES
        }
    }

    /**
     * Incremental `O(N)` synchronizer fusing streaming [TimedWord]s and live [DiarizationSegment]s.
     *
     * Once a turn passes [commitLagMs] or ends with sentence punctuation (`.?!`), it is frozen
     * permanently into [frozenTurns] and its words are removed from the active alignment window.
     * Subsequent chunks only align the small active window, keeping CPU constant across 60-minute
     * recordings and guaranteeing committed speaker bubbles never retroactively flip.
     */
    internal class LiveCaptionSynchronizer(
        private val commitLagMs: Long = COMMIT_LAG_MS,
    ) {
        private val frozenTurns = ArrayList<AlignedTurn>()
        private val seenSpeakers = LinkedHashSet<String>()
        private val pendingWords = ArrayList<TimedWord>()
        private val pendingSegments = ArrayList<DiarizationSegment>()
        private var committedWatermarkMs = 0L

        fun reset() {
            frozenTurns.clear()
            seenSpeakers.clear()
            pendingWords.clear()
            pendingSegments.clear()
            committedWatermarkMs = 0L
        }

        fun ingest(
            newWords: List<TimedWord>,
            newSegments: List<DiarizationSegment>,
            streamCursorMs: Long,
            thermalMode: ThermalExecutionMode = ThermalExecutionMode.NORMAL,
            notice: LiveNotice = LiveNotice.NONE,
            finalizeAll: Boolean = false,
        ): LiveTranscriptSnapshot {
            if (newWords.isNotEmpty()) pendingWords.addAll(newWords)
            if (newSegments.isNotEmpty()) pendingSegments.addAll(newSegments)

            if (pendingWords.isEmpty()) {
                return LiveTranscriptSnapshot(
                    committedTurns = frozenTurns.toList(),
                    tentativeTurn = null,
                    detectedSpeakerCount = seenSpeakers.size,
                    thermalMode = thermalMode,
                    notice = notice,
                )
            }

            val effectiveSegments = if (pendingSegments.isEmpty()) {
                val end = maxOf(streamCursorMs, pendingWords.maxOf { it.endMs }).coerceAtLeast(committedWatermarkMs + 1L)
                listOf(DiarizationSegment("speaker_1", committedWatermarkMs, end))
            } else {
                pendingSegments
            }

            val activeAligned = OfflineSttDictationEngine.resolveUnknownSpeakers(
                turns = TranscriptAligner.align(words = pendingWords, segments = effectiveSegments),
                diarizationSegments = effectiveSegments,
            )

            if (finalizeAll) {
                for (t in activeAligned) {
                    val finalized = t.copy(isProvisional = false)
                    frozenTurns.add(finalized)
                    seenSpeakers.add(finalized.speakerId)
                }
                pendingWords.clear()
                pendingSegments.clear()
                committedWatermarkMs = streamCursorMs
                return LiveTranscriptSnapshot(
                    committedTurns = frozenTurns.toList(),
                    tentativeTurn = null,
                    detectedSpeakerCount = seenSpeakers.size,
                    thermalMode = thermalMode,
                    notice = notice,
                )
            }

            val cutoffMs = (streamCursorMs - commitLagMs).coerceAtLeast(0L)
            var tentative: AlignedTurn? = null
            var newlyFrozenEndMs = committedWatermarkMs

            for (i in activeAligned.indices) {
                val turn = activeAligned[i]
                val isLast = i == activeAligned.lastIndex
                val isTentative = isLast && turn.endMs > cutoffMs && !endsWithSentencePunctuation(turn.text)
                if (isTentative) {
                    tentative = turn.copy(isProvisional = true)
                    seenSpeakers.add(tentative.speakerId)
                } else {
                    val frozen = turn.copy(isProvisional = false)
                    frozenTurns.add(frozen)
                    seenSpeakers.add(frozen.speakerId)
                    newlyFrozenEndMs = maxOf(newlyFrozenEndMs, frozen.endMs)
                }
            }

            if (newlyFrozenEndMs > committedWatermarkMs) {
                committedWatermarkMs = newlyFrozenEndMs
                pendingWords.removeAll { it.endMs <= committedWatermarkMs }
                // Keep segments overlapping or after the watermark (with small margin for boundary words)
                pendingSegments.removeAll { it.endMs < (committedWatermarkMs - 500L).coerceAtLeast(0L) }
            }

            return LiveTranscriptSnapshot(
                committedTurns = frozenTurns.toList(),
                tentativeTurn = tentative,
                detectedSpeakerCount = seenSpeakers.size,
                thermalMode = thermalMode,
                notice = notice,
            )
        }

        private fun endsWithSentencePunctuation(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.last() in ".?!"
        }
    }

    @Volatile
    private var activeRingBuffer: StreamingAudioRingBuffer = StreamingAudioRingBuffer()
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val sessionCounter = AtomicLong(0L)
    @Volatile
    private var activeSessionToken: Long = 0L
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lastSnapshot: LiveTranscriptSnapshot = LiveTranscriptSnapshot()
    @Volatile
    private var lastStreamCursorMs: Long = 0L
    @Volatile
    private var lastFlushedCleanly: Boolean = false
    @Volatile
    private var lastHadFatalOrThermalStop: Boolean = false

    fun isRunning(): Boolean = running.get()

    /** Pushes PCM16 audio into the currently active session's ring buffer without blocking. */
    fun pushPcm16(pcm: ShortArray, count: Int) {
        if (!running.get()) return
        activeRingBuffer.pushPcm16(pcm, count)
    }

    /**
     * Starts live streaming ASR (+ experimental live 8-speaker diarization if installed) on a
     * dedicated `hanami-dictation-live` thread. Returns `false` if models are missing, device RAM
     * is too low, or a previous worker thread is still shutting down.
     */
    fun start(
        languageHint: LiveLanguageHint,
        onSnapshot: (LiveTranscriptSnapshot) -> Unit,
    ): Boolean {
        val asrStore = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        if (!asrStore.isReady() || !hasEnoughRamForLiveMode(context)) return false
        if (!running.compareAndSet(false, true)) return false

        val token = sessionCounter.incrementAndGet()
        activeSessionToken = token
        val sessionRing = StreamingAudioRingBuffer()
        activeRingBuffer = sessionRing
        cancelled.set(false)
        lastSnapshot = LiveTranscriptSnapshot()
        lastStreamCursorMs = 0L
        lastFlushedCleanly = false
        lastHadFatalOrThermalStop = false

        fun emit(snap: LiveTranscriptSnapshot) {
            if (activeSessionToken == token) {
                lastSnapshot = snap
                onSnapshot(snap)
            }
        }

        val diarStore = VerifiedOnnxPackStore.forNemotronStreamingDiarizer(context)
        val thread = Thread({
            val hpf = DictationAudioPreprocessor.StreamingHighPassFilter()
            val mel = StreamingMelExtractor()
            val sync = LiveCaptionSynchronizer()
            val thermal = ThermalThrottleController(context) { /* polled via currentMode on each chunk */ }
            var asrEngine: NemotronStreamingAsrEngine? = null
            var diarEngine: NemotronStreamingDiarizer? = null
            var diarizerUnavailable = false
            var diarizerSkippedChunks = 0
            var streamCursorMs = 0L
            var stage = "INIT_THERMAL"

            try {
                thermal.start()
                stage = "INIT_ASR_OPEN"
                asrEngine = NemotronStreamingAsrEngine.open(context, asrStore)
                com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                    context,
                    com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_MODEL,
                    0L,
                    "mode=live,pack=nemotron_live_asr,stage=OPEN_OK,${asrEngine.diagnosticsSummary}",
                )
                if (diarStore.isReady()) {
                    stage = "INIT_DIAR_OPEN"
                    try {
                        diarEngine = NemotronStreamingDiarizer.open(diarStore, numThreads = 4)
                        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                            context,
                            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                            0L,
                            "mode=live,stage=INIT,outcome=READY,pack=nemotron_live_diar",
                        )
                    } catch (t: Throwable) {
                        Log.w(TAG, "Live diarizer unavailable; continuing with live ASR only", t)
                        val errName = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(t.javaClass.simpleName)
                        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                            context,
                            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                            0L,
                            "mode=live,stage=INIT,outcome=FAILED,err=$errName",
                        )
                        diarEngine = null
                        diarizerUnavailable = true
                        emit(lastSnapshot.copy(notice = LiveNotice.DIARIZER_UNAVAILABLE))
                    }
                }

                stage = "STREAM_LOOP"
                val chunkBuf = FloatArray(CHUNK_SAMPLES_560MS)
                while (!cancelled.get()) {
                    val mode = thermal.currentMode
                    if (mode == ThermalExecutionMode.RECORD_ONLY) {
                        lastHadFatalOrThermalStop = true
                        try { diarEngine?.close() } catch (_: Throwable) {}
                        diarEngine = null
                        try { asrEngine?.close() } catch (_: Throwable) {}
                        asrEngine = null
                        emit(sync.ingest(emptyList(), emptyList(), streamCursorMs, mode, notice = LiveNotice.THERMAL_PAUSED))
                        break
                    }

                    val targetSamples = if (mode == ThermalExecutionMode.THROTTLED) {
                        CHUNK_SAMPLES_560MS * 2
                    } else {
                        CHUNK_SAMPLES_560MS
                    }
                    if (sessionRing.availableToRead() < targetSamples) {
                        if (sessionRing.isClosed()) break
                        try { Thread.sleep(30L) } catch (_: InterruptedException) { break }
                        continue
                    }

                    val readBuf = if (targetSamples == chunkBuf.size) chunkBuf else FloatArray(targetSamples)
                    val popRes = sessionRing.popWithGap(readBuf, targetSamples)
                    if (popRes.droppedBeforeRead > 0L) {
                        val gapMs = (popRes.droppedBeforeRead * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                        val gapMelFrames = (popRes.droppedBeforeRead / StreamingMelExtractor.FRAME_SHIFT).toInt()
                        streamCursorMs += gapMs
                        asrEngine?.advanceTimeOffsetMs(gapMs)
                        diarEngine?.skipFrames(gapMelFrames)
                    }
                    val got = popRes.samplesRead
                    if (got <= 0) continue
                    val raw = if (got == readBuf.size) readBuf else readBuf.copyOf(got)

                    // Wave 1 in-place HPF + Shared 128-bin Log-Mel computed ONCE for both ASR and Diarizer
                    hpf.processInPlace(raw)
                    val melChunk = mel.acceptSamples(raw)
                    streamCursorMs += (got.toLong() * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                    lastStreamCursorMs = streamCursorMs
                    if (melChunk.frameCount <= 0) continue

                    val words = asrEngine?.acceptMelChunk(melChunk, languageHint, cancelled).orEmpty()
                    val runDiar = shouldRunLiveDiarizer(mode, diarEngine != null, sessionRing.availableToRead())
                    val segs = if (runDiar) {
                        diarEngine?.acceptMelChunk(melChunk, cancelled).orEmpty()
                    } else {
                        if (mode == ThermalExecutionMode.NORMAL && diarEngine != null) diarizerSkippedChunks++
                        diarEngine?.skipFrames(melChunk.frameCount).orEmpty()
                    }
                    val stepNotice = when {
                        mode == ThermalExecutionMode.THROTTLED -> LiveNotice.THERMAL_THROTTLED
                        diarizerUnavailable -> LiveNotice.DIARIZER_UNAVAILABLE
                        else -> LiveNotice.NONE
                    }
                    emit(sync.ingest(words, segs, streamCursorMs, mode, notice = stepNotice))
                }

                // Finalize any trailing audio & lookahead word when recording stops cleanly
                if (!cancelled.get() && !lastHadFatalOrThermalStop && asrEngine != null) {
                    stage = "FLUSH"
                    val tailAvail = sessionRing.availableToRead()
                    if (tailAvail > 0) {
                        val tail = FloatArray(tailAvail)
                        val popRes = sessionRing.popWithGap(tail, tailAvail)
                        if (popRes.droppedBeforeRead > 0L) {
                            val gapMs = (popRes.droppedBeforeRead * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                            val gapMelFrames = (popRes.droppedBeforeRead / StreamingMelExtractor.FRAME_SHIFT).toInt()
                            streamCursorMs += gapMs
                            asrEngine.advanceTimeOffsetMs(gapMs)
                            diarEngine?.skipFrames(gapMelFrames)
                        }
                        if (popRes.samplesRead > 0) {
                            val tailSlice = tail.copyOf(popRes.samplesRead)
                            hpf.processInPlace(tailSlice)
                            val melChunk = mel.acceptSamples(tailSlice)
                            streamCursorMs += (popRes.samplesRead.toLong() * 1000L) / StreamingMelExtractor.SAMPLE_RATE
                            lastStreamCursorMs = streamCursorMs
                            if (melChunk.frameCount > 0) {
                                val tailWords = asrEngine.acceptMelChunk(melChunk, languageHint, cancelled)
                                val tailSegs = diarEngine?.acceptMelChunk(melChunk, cancelled).orEmpty()
                                sync.ingest(tailWords, tailSegs, streamCursorMs)
                            }
                        }
                    }
                    val flushedWords = asrEngine.flush(languageHint, cancelled)
                    val flushedSegs = diarEngine?.flush().orEmpty()
                    val finalNotice = if (diarizerUnavailable) LiveNotice.DIARIZER_UNAVAILABLE else LiveNotice.NONE
                    val finalSnap = sync.ingest(
                        flushedWords,
                        flushedSegs,
                        streamCursorMs,
                        notice = finalNotice,
                        finalizeAll = true,
                    )
                    lastFlushedCleanly = !cancelled.get()
                    if (diarizerSkippedChunks > 0) {
                        com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                            context,
                            com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_DIARIZE,
                            lastStreamCursorMs,
                            "mode=live,stage=STREAM,outcome=PARTIAL_SKIP,skippedChunks=$diarizerSkippedChunks",
                        )
                    }
                    emit(finalSnap)
                }
            } catch (oom: OutOfMemoryError) {
                lastHadFatalOrThermalStop = true
                Log.w(TAG, "Live dictation ran out of memory; raw WAV recording preserved", oom)
                if (!cancelled.get()) {
                    com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                        context,
                        com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_TRANSCRIBE,
                        lastStreamCursorMs,
                        "mode=live,stage=$stage,outcome=OOM,pack=nemotron_live_asr",
                    )
                    emit(lastSnapshot.copy(notice = LiveNotice.OUT_OF_MEMORY))
                }
            } catch (e: Throwable) {
                lastHadFatalOrThermalStop = true
                Log.w(TAG, "Live dictation error at stage=$stage; raw WAV recording preserved", e)
                if (!cancelled.get()) {
                    val errName = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(e.javaClass.simpleName)
                    val safeMsg = com.notcherry.lfm3pocket.LocalDiagnostics.sanitizeToken(e.message, maxLen = 140)
                    com.notcherry.lfm3pocket.LocalDiagnostics.recordIfApp(
                        context,
                        com.notcherry.lfm3pocket.LocalDiagnostics.Kind.DICTATION_TRANSCRIBE,
                        lastStreamCursorMs,
                        "mode=live,stage=$stage,outcome=ERROR,err=$errName,msg=$safeMsg",
                    )
                    emit(lastSnapshot.copy(notice = LiveNotice.RUNTIME_ERROR))
                }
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

    /**
     * Signals end-of-stream, waits up to 8 seconds for final flush, and returns a
     * [LiveFinalizeResult] indicating whether the live transcript is complete and drop-free.
     * Never forces `running = false` while the worker thread is still alive.
     */
    fun stopAndFinalize(discard: Boolean = false): LiveFinalizeResult {
        if (discard) cancelled.set(true)
        val ring = activeRingBuffer
        ring.markClosed()
        val t = workerThread
        var timedOut = false
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(FINALIZE_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (t.isAlive) {
                timedOut = true
                // Prevent late callbacks from overwriting UI state after stop returns
                activeSessionToken = sessionCounter.incrementAndGet()
            } else {
                workerThread = null
            }
        }
        val dropped = ring.droppedCount()
        val snap = lastSnapshot
        val cleanComplete = !discard &&
            !timedOut &&
            lastFlushedCleanly &&
            !lastHadFatalOrThermalStop &&
            dropped == 0L &&
            snap.notice == LiveNotice.NONE &&
            snap.thermalMode != ThermalExecutionMode.RECORD_ONLY
        return LiveFinalizeResult(
            snapshot = snap,
            isCleanComplete = cleanComplete,
            streamCursorMs = lastStreamCursorMs,
            droppedSamples = dropped,
            timedOut = timedOut,
        )
    }
}
