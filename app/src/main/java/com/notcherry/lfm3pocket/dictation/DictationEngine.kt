package com.notcherry.lfm3pocket.dictation

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pluggable offline transcription + diarization engine contract.
 *
 * Phase 1 ships [WavWaveformAndSegmentEngine] so recorded 16 kHz WAV sessions
 * work immediately offline for waveform scrubbing, speech-region segmentation,
 * speaker editing, Agent handoff, and multi-format export. Once the optional
 * SHA-256-pinned Parakeet TDT 0.6B v3 + pyannote-3.0 + CAM++ pack is installed,
 * a `SherpaOnnxDictationEngine` plugs directly into this interface.
 */
interface DictationTranscriptionEngine {
    val engineLabel: String
    fun transcribeAndDiarize(
        wavFile: File,
        enrolledProfiles: List<EnrolledVoiceprint>,
    ): Result

    data class Result(
        val turns: List<AlignedTurn>,
        val speakerNames: Map<String, String>,
        val centroids: Map<String, FloatArray>,
        val languageHint: String,
    )
}

object WavWaveformAndSegmentEngine : DictationTranscriptionEngine {
    override val engineLabel: String = "Offline Speech Segmenter (Parakeet TDT v3 pack optional)"

    /**
     * Downsamples a 16 kHz mono PCM16 WAV file into [barCount] normalized amplitude bars
     * for rendering the touch-scrubbable waveform without loading the whole file into RAM.
     */
    fun extractWaveformBars(wavFile: File, barCount: Int = 72): FloatArray {
        if (!wavFile.isFile || wavFile.length() <= 44L || barCount <= 0) {
            return FloatArray(barCount.coerceAtLeast(1)) { 0.12f }
        }
        val pcmBytes = wavFile.length() - 44L
        val totalSamples = pcmBytes / 2L
        if (totalSamples <= 0L) return FloatArray(barCount) { 0.12f }

        val samplesPerBar = maxOf(1L, totalSamples / barCount)
        val bars = FloatArray(barCount)
        val buf = ByteArray(4096)
        RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(44L)
            for (b in 0 until barCount) {
                val targetBytes = minOf(samplesPerBar * 2L, 4096L).toInt()
                val startByte = 44L + (b.toLong() * samplesPerBar * 2L)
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
    ): DictationTranscriptionEngine.Result {
        val pcmBytes = (wavFile.length() - 44L).coerceAtLeast(0L)
        val durationMs = (pcmBytes / 2L) * 1000L / DictationAudioRecorder.SAMPLE_RATE
        if (durationMs <= 0L) {
            return DictationTranscriptionEngine.Result(
                turns = emptyList(),
                speakerNames = emptyMap(),
                centroids = emptyMap(),
                languageHint = "auto",
            )
        }

        // Detect active speech windows using 32 ms energy frames so recorded audio
        // immediately produces seekable timeline segments even before Parakeet weights are downloaded.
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
                text = "[Recorded audio segment ${idx + 1} — install Parakeet TDT v3 pack in Settings for local 25-language neural transcription]",
                isProvisional = true,
            )
        }
        return DictationTranscriptionEngine.Result(
            turns = turns,
            speakerNames = mapOf("speaker_1" to "Speaker 1"),
            centroids = emptyMap(),
            languageHint = "auto",
        )
    }

    private fun detectSpeechWindows(wavFile: File): List<Pair<Long, Long>> {
        val frameSamples = 512 // 32 ms @ 16 kHz
        val frameBytes = ByteArray(frameSamples * 2)
        val windows = ArrayList<Pair<Long, Long>>()
        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechMs = 0L
        var frameIdx = 0L

        RandomAccessFile(wavFile, "r").use { raf ->
            if (raf.length() <= 44L) return emptyList()
            raf.seek(44L)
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
