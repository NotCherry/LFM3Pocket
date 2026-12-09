package com.notcherry.lfm3pocket.dictation

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pluggable offline transcription + diarization engine contract (ADR 0058).
 *
 * Phase 1 ships [WavWaveformAndSegmentEngine] for offline 16 kHz WAV waveform extraction
 * and speech-region segmentation (audio-only mode). A future neural pack (Parakeet TDT 0.6B v3
 * + Silero VAD v5 + pyannote-3.0 + CAM++) plugs directly into this interface.
 */
interface DictationTranscriptionEngine {
    val isAudioOnly: Boolean

    fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): Result

    data class Result(
        val turns: List<AlignedTurn>,
        val speakerNames: Map<String, String>,
        val centroids: Map<String, FloatArray>,
        val languageHint: String,
    )
}

object WavWaveformAndSegmentEngine : DictationTranscriptionEngine {
    override val isAudioOnly: Boolean = true

    /**
     * Downsamples a 16 kHz mono PCM16 WAV file into [barCount] normalized amplitude bars
     * for rendering the touch-scrubbable waveform without loading the whole file into RAM.
     */
    fun extractWaveformBars(wavFile: File, barCount: Int = 72): FloatArray {
        if (!wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES || barCount <= 0) {
            return FloatArray(barCount.coerceAtLeast(1)) { 0.12f }
        }
        val pcmBytes = wavFile.length() - DictationAudioRecorder.HEADER_BYTES
        val totalSamples = pcmBytes / 2L
        if (totalSamples <= 0L) return FloatArray(barCount) { 0.12f }

        val samplesPerBar = maxOf(1L, totalSamples / barCount)
        val bars = FloatArray(barCount)
        val buf = ByteArray(4096)
        RandomAccessFile(wavFile, "r").use { raf ->
            for (b in 0 until barCount) {
                val targetBytes = minOf(samplesPerBar * 2L, 4096L).toInt()
                val startByte = DictationAudioRecorder.HEADER_BYTES + (b.toLong() * samplesPerBar * 2L)
                if (startByte >= wavFile.length()) {
                    bars[b] = 0.08f
                    continue
                }
                raf.seek(startByte)
                val read = raf.read(buf, 0, targetBytes)
                if (read < 2) {
                    bars[b] = 0.08f
                    continue
                }
                var sumSq = 0.0
                val n = read / 2
                for (i in 0 until n) {
                    val sample = (buf[i * 2].toInt() and 0xFF) or (buf[i * 2 + 1].toInt() shl 8)
                    sumSq += (sample * sample).toDouble()
                }
                val rms = sqrt(sumSq / n).toFloat() / 32768f
                bars[b] = (rms * 5.0f).coerceIn(0.08f, 1.0f)
            }
        }
        return bars
    }

    override fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
        defaultSpeakerName: String,
        segmentLabelFormatter: (index: Int) -> String,
    ): DictationTranscriptionEngine.Result {
        val pcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) {
            return DictationTranscriptionEngine.Result(
                turns = emptyList(),
                speakerNames = emptyMap(),
                centroids = emptyMap(),
                languageHint = "audio",
            )
        }

        val segments = detectSpeechWindows(wavFile)
        val effectiveSegments = if (segments.isEmpty()) {
            listOf(0L to durationMs)
        } else {
            segments
        }

        val turns = effectiveSegments.mapIndexed { idx, (startMs, endMs) ->
            AlignedTurn(
                speakerId = "speaker_1",
                startMs = startMs,
                endMs = endMs.coerceAtLeast(startMs),
                text = segmentLabelFormatter(idx + 1),
                isProvisional = true,
            )
        }
        return DictationTranscriptionEngine.Result(
            turns = turns,
            speakerNames = mapOf("speaker_1" to defaultSpeakerName),
            centroids = emptyMap(),
            languageHint = "audio",
        )
    }

    internal fun detectSpeechWindows(wavFile: File): List<Pair<Long, Long>> {
        val frameSamples = 512 // 32 ms @ 16 kHz
        val frameBytes = ByteArray(frameSamples * 2)
        val windows = ArrayList<Pair<Long, Long>>()
        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechMs = 0L
        var frameIdx = 0L

        RandomAccessFile(wavFile, "r").use { raf ->
            if (raf.length() <= DictationAudioRecorder.HEADER_BYTES) return emptyList()
            raf.seek(DictationAudioRecorder.HEADER_BYTES.toLong())
            while (true) {
                val read = raf.read(frameBytes)
                if (read < 2) break
                val samples = read / 2
                var peak = 0
                for (i in 0 until samples) {
                    val s = (frameBytes[i * 2].toInt() and 0xFF) or (frameBytes[i * 2 + 1].toInt() shl 8)
                    val a = abs(s)
                    if (a > peak) peak = a
                }
                val nowMs = (frameIdx * frameSamples * 1000L) / DictationAudioRecorder.SAMPLE_RATE
                val loud = peak >= 700
                if (loud) {
                    if (!inSpeech) {
                        inSpeech = true
                        speechStartMs = nowMs
                    }
                    lastSpeechMs = nowMs + 32L
                } else if (inSpeech && (nowMs - lastSpeechMs) >= 650L) {
                    if (lastSpeechMs - speechStartMs >= 250L) {
                        windows.add(speechStartMs to lastSpeechMs)
                    }
                    inSpeech = false
                }
                frameIdx++
            }
        }
        if (inSpeech && lastSpeechMs - speechStartMs >= 250L) {
            windows.add(speechStartMs to lastSpeechMs)
        }
        return windows
    }
}
