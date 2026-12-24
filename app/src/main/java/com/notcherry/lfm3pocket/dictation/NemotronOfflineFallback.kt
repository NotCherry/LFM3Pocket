package com.notcherry.lfm3pocket.dictation

import android.content.Context
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.alignSpeakerForWindow
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.buildSpeakerNames
import com.notcherry.lfm3pocket.dictation.OfflineSttDictationEngine.Companion.resolveUnknownSpeakers
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Chunked offline adapter reusing an installed Nemotron 3.5 Live Streaming ASR pack so users
 * who downloaded Nemotron don't need a second ~671 MB Parakeet pack for post-recording notes.
 */
internal object NemotronOfflineFallback {

    fun transcribe(
        context: Context,
        wavFile: File,
        windows: List<Pair<Long, Long>>,
        defaultSpeakerName: String,
        existingTurns: List<AlignedTurn>,
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        diarizationOutcome: DiarizationOutcome?,
        speakerNameFormatter: ((Int) -> String)?,
        diarizationWarning: String?,
        cancelled: AtomicBoolean,
    ): OfflineTranscribeOutcome {
        val store = VerifiedOnnxPackStore.forNemotronStreamingAsr(context)
        if (!store.isReady()) {
            return OfflineTranscribeOutcome.Unavailable("Nemotron 3.5 Streaming ASR pack is not installed")
        }
        val transcribedTurns = ArrayList<AlignedTurn>(windows.size)
        val allTimedWords = ArrayList<TimedWord>()
        try {
            NemotronStreamingAsrEngine.open(context, store).use { engine ->
                var firstWindow = true
                for ((startMs, endMs) in windows) {
                    if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
                    val rawPcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, startMs, endMs)
                    if (rawPcm.isEmpty()) continue
                    if (!firstWindow) engine.reset()
                    firstWindow = false
                    val windowWords = decodeWindow(engine, rawPcm, cancelled) ?: return OfflineTranscribeOutcome.Cancelled
                    if (diarization != null) {
                        allTimedWords.addAll(clampAndShiftWords(windowWords, startMs, endMs))
                    } else {
                        val text = windowWords.joinToString(" ") { it.text.trim() }.trim()
                        if (text.isNotEmpty()) {
                            transcribedTurns.add(
                                AlignedTurn(
                                    speakerId = alignSpeakerForWindow(startMs, endMs, existingTurns),
                                    startMs = startMs,
                                    endMs = endMs.coerceAtLeast(startMs),
                                    text = text,
                                    isProvisional = false,
                                ),
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
            return OfflineTranscribeOutcome.Error(t.message ?: t.javaClass.simpleName)
        }

        if (cancelled.get()) return OfflineTranscribeOutcome.Cancelled
        return buildOutcome(
            diarization = diarization,
            diarizationOutcome = diarizationOutcome,
            diarizationWarning = diarizationWarning,
            allTimedWords = allTimedWords,
            transcribedTurns = transcribedTurns,
            defaultSpeakerName = defaultSpeakerName,
            speakerNameFormatter = speakerNameFormatter,
        )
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
        while (offset < rawPcm.size) {
            if (cancelled.get()) return null
            val end = minOf(offset + chunkSamples, rawPcm.size)
            val melChunk = mel.acceptSamples(rawPcm.copyOfRange(offset, end))
            if (melChunk.frameCount > 0) {
                out.addAll(engine.acceptMelChunk(melChunk, LiveLanguageHint.AUTO, cancelled))
            }
            offset = end
        }
        if (cancelled.get()) return null
        out.addAll(engine.flush(LiveLanguageHint.AUTO, cancelled))
        return out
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

    private fun buildOutcome(
        diarization: NeuralSpeakerDiarizer.DiarizationResult?,
        diarizationOutcome: DiarizationOutcome?,
        diarizationWarning: String?,
        allTimedWords: List<TimedWord>,
        transcribedTurns: List<AlignedTurn>,
        defaultSpeakerName: String,
        speakerNameFormatter: ((Int) -> String)?,
    ): OfflineTranscribeOutcome {
        if (diarization != null) {
            if (allTimedWords.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            val aligned = resolveUnknownSpeakers(
                turns = TranscriptAligner.align(words = allTimedWords, segments = diarization.segments),
                diarizationSegments = diarization.segments,
            )
            if (aligned.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
            return OfflineTranscribeOutcome.Success(
                DictationTranscriptionEngine.Result(
                    turns = aligned,
                    speakerNames = buildSpeakerNames(aligned, diarization.matchedProfiles, defaultSpeakerName, speakerNameFormatter),
                    centroids = diarization.centroids,
                    languageHint = "multi",
                    matchedProfiles = diarization.matchedProfiles.mapValues { it.value.profileId },
                    diarizationWarning = diarizationWarning,
                    diarizationOutcome = diarizationOutcome,
                ),
            )
        }
        if (transcribedTurns.isEmpty()) return OfflineTranscribeOutcome.NoSpeech
        return OfflineTranscribeOutcome.Success(
            DictationTranscriptionEngine.Result(
                turns = transcribedTurns,
                speakerNames = buildSpeakerNames(transcribedTurns, emptyMap(), defaultSpeakerName, speakerNameFormatter),
                centroids = emptyMap(),
                languageHint = "multi",
                diarizationWarning = diarizationWarning,
                diarizationOutcome = diarizationOutcome,
            ),
        )
    }
}
