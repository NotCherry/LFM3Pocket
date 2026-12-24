package com.notcherry.lfm3pocket.dictation

import android.content.Context
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.alignSpeakerForWindow
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.buildSpeakerNames
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.resolveUnknownSpeakers
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal data class OfflineTranscribeRequest(
    val wavFile: File,
    val windows: List<Pair<Long, Long>>,
    val defaultSpeakerName: String,
    val existingTurns: List<AlignedTurn>,
    val diarization: NeuralSpeakerDiarizer.DiarizationResult?,
    val diarizationOutcome: DiarizationOutcome?,
    val speakerNameFormatter: ((Int) -> String)?,
    val diarizationWarning: String?,
)

/**
 * Chunked offline adapter reusing an installed Nemotron 3.5 Live Streaming ASR pack so users
 * who downloaded Nemotron don't need a second ~671 MB Parakeet pack for post-recording notes.
 */
internal object NemotronOfflineFallback {

    @Suppress("TooGenericExceptionCaught") // Must catch Throwable (including OOM/JNI errors) to report cleanly.
    fun transcribe(
        context: Context,
        request: OfflineTranscribeRequest,
        cancelled: AtomicBoolean,
    ): OfflineTranscribeOutcome {
        val store = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        if (!store.isReady()) {
            return OfflineTranscribeOutcome.Unavailable("Nemotron 3.5 Streaming ASR pack is not installed")
        }
        val transcribedTurns = ArrayList<AlignedTurn>(request.windows.size)
        val allTimedWords = ArrayList<TimedWord>()
        val failure = try {
            NemotronStreamingAsrEngine.open(context, store).use { engine ->
                decodeWindows(engine, request, transcribedTurns, allTimedWords, cancelled)
            }
        } catch (t: Throwable) {
            if (cancelled.get()) {
                OfflineTranscribeOutcome.Cancelled
            } else {
                OfflineTranscribeOutcome.Error(t.message ?: t.javaClass.simpleName)
            }
        }
        return failure ?: if (cancelled.get()) {
            OfflineTranscribeOutcome.Cancelled
        } else {
            buildOutcome(request, allTimedWords, transcribedTurns)
        }
    }

    private fun decodeWindows(
        engine: NemotronStreamingAsrEngine,
        request: OfflineTranscribeRequest,
        transcribedTurns: MutableList<AlignedTurn>,
        allTimedWords: MutableList<TimedWord>,
        cancelled: AtomicBoolean,
    ): OfflineTranscribeOutcome? {
        var firstWindow = true
        var result: OfflineTranscribeOutcome? = null
        var index = 0
        while (result == null && index < request.windows.size) {
            val (startMs, endMs) = request.windows[index]
            index += 1
            val rawPcm = if (cancelled.get()) {
                FloatArray(0)
            } else {
                WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(request.wavFile, startMs, endMs)
            }
            when {
                cancelled.get() -> result = OfflineTranscribeOutcome.Cancelled
                rawPcm.isEmpty() -> Unit
                else -> {
                    if (!firstWindow) engine.reset()
                    firstWindow = false
                    val windowWords = decodeWindow(engine, rawPcm, cancelled)
                    if (windowWords == null) {
                        result = OfflineTranscribeOutcome.Cancelled
                    } else {
                        collectWindowWords(windowWords, startMs to endMs, request, transcribedTurns, allTimedWords)
                    }
                }
            }
        }
        return result
    }

    private fun collectWindowWords(
        windowWords: List<TimedWord>,
        range: Pair<Long, Long>,
        request: OfflineTranscribeRequest,
        transcribedTurns: MutableList<AlignedTurn>,
        allTimedWords: MutableList<TimedWord>,
    ) {
        val (startMs, endMs) = range
        if (request.diarization != null) {
            allTimedWords.addAll(clampAndShiftWords(windowWords, startMs, endMs))
            return
        }
        val text = windowWords.joinToString(" ") { it.text.trim() }.trim()
        if (text.isNotEmpty()) {
            transcribedTurns.add(
                AlignedTurn(
                    speakerId = alignSpeakerForWindow(startMs, endMs, request.existingTurns),
                    startMs = startMs,
                    endMs = endMs.coerceAtLeast(startMs),
                    text = text,
                    isProvisional = false,
                ),
            )
        }
    }

    private fun decodeWindow(
        engine: NemotronStreamingAsrEngine,
        rawPcm: FloatArray,
        cancelled: AtomicBoolean,
    ): List<TimedWord>? {
        val hpf = DictationAudioPreprocessor.StreamingHighPassFilter()
        val mel = StreamingMelExtractor()
        val chunkSamples = LiveDictationCoordinator.CHUNK_SAMPLES_560MS
        hpf.processInPlace(rawPcm)
        val out = ArrayList<TimedWord>()
        var offset = 0
        var wasCancelled = false
        while (offset < rawPcm.size) {
            if (cancelled.get()) {
                wasCancelled = true
                break
            }
            val end = minOf(offset + chunkSamples, rawPcm.size)
            val melChunk = mel.acceptSamples(rawPcm.copyOfRange(offset, end))
            if (melChunk.frameCount > 0) {
                out.addAll(engine.acceptMelChunk(melChunk, LiveLanguageHint.AUTO, cancelled))
            }
            offset = end
        }
        return if (wasCancelled || cancelled.get()) {
            null
        } else {
            out.addAll(engine.flush(LiveLanguageHint.AUTO, cancelled))
            out
        }
    }

    /** Clamps shifted words to `[startMs, endMs]` so trailing 560 ms silence padding never overshoots. */
    internal fun clampAndShiftWords(words: List<TimedWord>, startMs: Long, endMs: Long): List<TimedWord> {
        val safeEnd = endMs.coerceAtLeast(startMs)
        return words.map { w ->
            val shiftedStart = (startMs + w.startMs).coerceIn(startMs, safeEnd)
            val shiftedEnd = (startMs + w.endMs).coerceIn(shiftedStart, safeEnd)
            w.copy(startMs = shiftedStart, endMs = shiftedEnd)
        }
    }

    internal fun buildOutcome(
        request: OfflineTranscribeRequest,
        allTimedWords: List<TimedWord>,
        transcribedTurns: List<AlignedTurn>,
    ): OfflineTranscribeOutcome {
        val diarization = request.diarization
        return if (diarization != null) {
            buildDiarizedOutcome(request, diarization, allTimedWords)
        } else {
            buildPlainOutcome(request, transcribedTurns)
        }
    }

    private fun buildDiarizedOutcome(
        request: OfflineTranscribeRequest,
        diarization: NeuralSpeakerDiarizer.DiarizationResult,
        allTimedWords: List<TimedWord>,
    ): OfflineTranscribeOutcome = if (allTimedWords.isEmpty()) {
        OfflineTranscribeOutcome.NoSpeech
    } else {
        val aligned = resolveUnknownSpeakers(
            turns = TranscriptAligner.align(words = allTimedWords, segments = diarization.segments),
            diarizationSegments = diarization.segments,
        )
        if (aligned.isEmpty()) {
            OfflineTranscribeOutcome.NoSpeech
        } else {
            val names = buildSpeakerNames(
                aligned,
                diarization.matchedProfiles,
                request.defaultSpeakerName,
                request.speakerNameFormatter,
            )
            OfflineTranscribeOutcome.Success(
                DictationTranscriptionEngine.Result(
                    turns = aligned,
                    speakerNames = names,
                    centroids = diarization.centroids,
                    languageHint = "multi",
                    matchedProfiles = diarization.matchedProfiles.mapValues { it.value.profileId },
                    diarizationWarning = request.diarizationWarning,
                    diarizationOutcome = request.diarizationOutcome,
                ),
            )
        }
    }

    private fun buildPlainOutcome(
        request: OfflineTranscribeRequest,
        transcribedTurns: List<AlignedTurn>,
    ): OfflineTranscribeOutcome {
        if (transcribedTurns.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
        val names = buildSpeakerNames(
            transcribedTurns,
            emptyMap(),
            request.defaultSpeakerName,
            request.speakerNameFormatter,
        )
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = names,
                centroids = emptyMap(),
                languageHint = "multi",
                diarizationWarning = request.diarizationWarning,
                diarizationOutcome = request.diarizationOutcome,
            ),
        )
    }
}
