package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device NVIDIA Parakeet TDT 0.6B v3 INT8 runner executing directly on Hanami's
 * bundled `onnxruntime-android:1.23.2` (`ai.onnxruntime.OrtSession`) with zero extra
 * native libraries. Supports 25 European languages including Polish (`pl`) and English (`en`)
 * with punctuation, capitalization, and native TDT duration steps (ADR 0065).
 *
 * Callers must [close] this instance after finishing a transcription pass to release
 * native ONNX Runtime memory promptly.
 */
class ParakeetTdtOnnxEngine private constructor(
    private val env: OrtEnvironment,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val joiner: OrtSession,
    private val idToToken: Array<String>,
    private val predRnnLayers: Int,
    private val predHidden: Int,
    private val subsamplingFactor: Int = DEFAULT_SUBSAMPLING_FACTOR,
) : AutoCloseable {

    internal data class TimedToken(
        val tokenId: Int,
        val startFrame: Int,
        val endFrame: Int,
    )

    companion object {
        private const val SENTENCEPIECE_SPACE = '\u2581'
        const val MAX_SYMBOLS_PER_STEP = 10
        private const val DEFAULT_PRED_LAYERS = 2
        private const val DEFAULT_PRED_HIDDEN = 640
        private const val DEFAULT_SUBSAMPLING_FACTOR = 8
        internal val DURATIONS = intArrayOf(0, 1, 2, 3, 4)

        fun open(
            context: Context,
            store: ParakeetTdtV3Store,
            numThreads: Int = 4,
        ): ParakeetTdtOnnxEngine {
            require(store.isReady()) { "Parakeet TDT v3 model pack is not installed" }
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                if (memInfo.lowMemory) {
                    throw IOException("Device memory is too low to load Parakeet TDT v3 (~800 MB RAM needed)")
                }
            }

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                // BASIC_OPT avoids multi-second graph optimization stalls & peak RAM spikes on 650 MB INT8.
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            var enc: OrtSession? = null
            var dec: OrtSession? = null
            var joi: OrtSession? = null
            try {
                enc = env.createSession(store.encoderFile().absolutePath, opts)
                dec = env.createSession(store.decoderFile().absolutePath, opts)
                joi = env.createSession(store.joinerFile().absolutePath, opts)
                val meta = enc.metadata.customMetadata
                val layers = meta["pred_rnn_layers"]?.toIntOrNull() ?: DEFAULT_PRED_LAYERS
                val hidden = meta["pred_hidden"]?.toIntOrNull() ?: DEFAULT_PRED_HIDDEN
                val subsampling = meta["subsampling_factor"]?.toIntOrNull()
                    ?.takeIf { it > 0 } ?: DEFAULT_SUBSAMPLING_FACTOR
                val tokens = parseTokensFile(store.tokensFile())
                require(tokens.isNotEmpty() && tokens.last() == "<blk>") {
                    "Parakeet TDT v3 tokens.txt must end with <blk> token"
                }
                return ParakeetTdtOnnxEngine(env, enc, dec, joi, tokens, layers, hidden, subsampling)
            } catch (t: Throwable) {
                try { joi?.close() } catch (_: Throwable) {}
                try { dec?.close() } catch (_: Throwable) {}
                try { enc?.close() } catch (_: Throwable) {}
                throw t
            } finally {
                try { opts.close() } catch (_: Throwable) {}
            }
        }

        internal fun parseTokensFile(file: File): Array<String> {
            val map = HashMap<Int, String>()
            var maxId = -1
            file.readLines(StandardCharsets.UTF_8).forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEach
                val sep = line.lastIndexOf(' ')
                if (sep <= 0) return@forEach
                val tok = line.substring(0, sep)
                val id = line.substring(sep + 1).trim().toIntOrNull() ?: return@forEach
                map[id] = tok
                if (id > maxId) maxId = id
            }
            require(maxId >= 0) { "tokens.txt is empty or invalid" }
            return Array(maxId + 1) { id -> map[id].orEmpty() }
        }

        internal fun decodeTokensToText(tokenIds: List<Int>, idToToken: Array<String>): String {
            if (tokenIds.isEmpty()) return ""
            val sb = StringBuilder()
            for (id in tokenIds) {
                if (id !in idToToken.indices) continue
                val tok = idToToken[id]
                if (tok.startsWith("<|") && tok.endsWith("|>")) continue
                if (tok == "<unk>" || tok == "<pad>" || tok == "<blk>") continue
                sb.append(tok)
            }
            return sb.toString()
                .replace(SENTENCEPIECE_SPACE, ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        /**
         * Groups frame-timed SentencePiece tokens into word-level [TimedWord] intervals
         * using the encoder frame stride ([frameMs], typically 80 ms for 8x subsampling).
         */
        internal fun tokensToTimedWords(
            tokens: List<TimedToken>,
            idToToken: Array<String>,
            frameMs: Long,
            chunkOffsetMs: Long,
            maxEndMs: Long,
        ): List<TimedWord> {
            if (tokens.isEmpty() || frameMs <= 0L) return emptyList()
            val clampedMax = maxEndMs.coerceAtLeast(chunkOffsetMs)
            val words = ArrayList<TimedWord>()
            val currentText = StringBuilder()
            var currentStartFrame = 0
            var currentEndFrame = 0

            fun flushWord() {
                val text = currentText.toString().trim()
                currentText.setLength(0)
                if (text.isEmpty()) return
                val startMs = (chunkOffsetMs + currentStartFrame.toLong() * frameMs)
                    .coerceIn(chunkOffsetMs, clampedMax)
                val rawEnd = (chunkOffsetMs + maxOf(currentEndFrame, currentStartFrame + 1).toLong() * frameMs)
                    .coerceIn(startMs, clampedMax)
                words.add(TimedWord(text = text, startMs = startMs, endMs = rawEnd))
            }

            for (tt in tokens) {
                if (tt.tokenId !in idToToken.indices) continue
                val rawTok = idToToken[tt.tokenId]
                if (rawTok.isEmpty()) continue
                if (rawTok.startsWith("<|") && rawTok.endsWith("|>")) continue
                if (rawTok == "<unk>" || rawTok == "<pad>" || rawTok == "<blk>") continue

                val startsNewWord = rawTok.startsWith(SENTENCEPIECE_SPACE)
                if (startsNewWord && currentText.isNotEmpty()) {
                    flushWord()
                }
                val piece = rawTok.replace(SENTENCEPIECE_SPACE, ' ').trim()
                if (piece.isEmpty()) continue

                if (currentText.isEmpty()) {
                    currentStartFrame = tt.startFrame
                    currentEndFrame = tt.endFrame
                } else {
                    currentEndFrame = maxOf(currentEndFrame, tt.endFrame)
                }
                currentText.append(piece)
            }
            flushWord()
            return words
        }

        /**
         * Pure-Kotlin TDT greedy decoding loop preserving exact encoder frame start/end indices
         * for word-level timestamp alignment with speaker diarization.
         */
        internal fun decodeTdtGreedyTimed(
            encFrames: Int,
            vocabSize: Int,
            blankId: Int,
            cancelled: AtomicBoolean,
            evalJoinerAtFrame: (frameIndex: Int) -> FloatArray,
            onEmitToken: (tokenId: Int) -> Unit,
        ): List<TimedToken> {
            val emitted = ArrayList<TimedToken>()
            var t = 0
            var symbolsOnStep = 0
            var validatedLogitsSize = false

            while (t < encFrames) {
                if (cancelled.get()) return emptyList()
                val logits = evalJoinerAtFrame(t)
                if (!validatedLogitsSize) {
                    require(logits.size == vocabSize + DURATIONS.size) {
                        "Unexpected joiner logits size ${logits.size}; expected ${vocabSize + DURATIONS.size}"
                    }
                    validatedLogitsSize = true
                }

                val tokenIdx = argmax(logits, 0, vocabSize)
                val durIdx = argmax(logits, vocabSize, DURATIONS.size)
                val skip = DURATIONS[durIdx]

                if (tokenIdx != blankId) {
                    val endFrame = (t + maxOf(1, skip)).coerceAtMost(encFrames)
                    emitted.add(TimedToken(tokenId = tokenIdx, startFrame = t, endFrame = endFrame))
                    onEmitToken(tokenIdx)
                    if (skip == 0) {
                        symbolsOnStep++
                        if (symbolsOnStep >= MAX_SYMBOLS_PER_STEP) {
                            t += 1
                            symbolsOnStep = 0
                        }
                    } else {
                        t += skip
                        symbolsOnStep = 0
                    }
                } else {
                    t += if (skip <= 0) 1 else skip
                    symbolsOnStep = 0
                }
            }
            return emitted
        }

        /**
         * Pure-Kotlin TDT greedy decoding loop extracted for deterministic JVM unit testing.
         * Validates `logits.size == vocabSize + DURATIONS.size`, enforces [MAX_SYMBOLS_PER_STEP]
         * when duration == 0, and advances by `DURATIONS[durIdx]` (or 1 on blank+0).
         */
        internal fun decodeTdtGreedy(
            encFrames: Int,
            vocabSize: Int,
            blankId: Int,
            cancelled: AtomicBoolean,
            evalJoinerAtFrame: (frameIndex: Int) -> FloatArray,
            onEmitToken: (tokenId: Int) -> Unit,
        ): List<Int> = decodeTdtGreedyTimed(
            encFrames = encFrames,
            vocabSize = vocabSize,
            blankId = blankId,
            cancelled = cancelled,
            evalJoinerAtFrame = evalJoinerAtFrame,
            onEmitToken = onEmitToken,
        ).map { it.tokenId }

        private fun argmax(values: FloatArray, offset: Int, length: Int): Int {
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            val end = minOf(values.size, offset + length)
            for (i in offset until end) {
                if (values[i] > bestVal) {
                    bestVal = values[i]
                    bestIdx = i - offset
                }
            }
            return bestIdx
        }

        private fun resolveName(available: Set<String>, preferred: String, fallbackIndex: Int): String {
            if (preferred in available) return preferred
            require(fallbackIndex in 0 until available.size) {
                "Missing ONNX input '$preferred' (available: $available)"
            }
            return available.elementAt(fallbackIndex)
        }
    }

    private val vocabSize: Int = idToToken.size
    private val blankId: Int = idToToken.size - 1

    private val encInAudio = resolveName(encoder.inputNames, "audio_signal", 0)
    private val encInLen = resolveName(encoder.inputNames, "length", 1)
    private val decInTargets = resolveName(decoder.inputNames, "targets", 0)
    private val decInLen = resolveName(decoder.inputNames, "target_length", 1)
    private val decInState0 = resolveName(decoder.inputNames, "input_states_1", 2)
    private val decInState1 = resolveName(decoder.inputNames, "input_states_2", 3)
    private val joinInEnc = resolveName(joiner.inputNames, "encoder_outputs", 0)
    private val joinInDec = resolveName(joiner.inputNames, "decoder_outputs", 1)

    /**
     * Transcribes a 16 kHz mono float32 audio chunk (<= 24 s) and returns UTF-8 text
     * (supporting Polish diacritics, English, and 23 other European languages).
     */
    fun transcribeChunk(pcm16kMono: FloatArray, cancelled: AtomicBoolean): String {
        val tokens = decodeChunkToTimedTokens(pcm16kMono, cancelled)
        return decodeTokensToText(tokens.map { it.tokenId }, idToToken)
    }

    /**
     * Transcribes a 16 kHz mono float32 audio chunk (<= 24 s) and returns word-level
     * [TimedWord] intervals anchored at [chunkOffsetMs] using Parakeet TDT's native
     * encoder frame stride (`subsamplingFactor * 10 ms`, typically 80 ms).
     */
    fun transcribeChunkWithTimestamps(
        pcm16kMono: FloatArray,
        chunkOffsetMs: Long,
        cancelled: AtomicBoolean,
    ): List<TimedWord> {
        if (cancelled.get() || pcm16kMono.isEmpty()) return emptyList()
        val tokens = decodeChunkToTimedTokens(pcm16kMono, cancelled)
        if (tokens.isEmpty() || cancelled.get()) return emptyList()
        val frameMs = (subsamplingFactor.toLong() * ParakeetMelSpectrogram.FRAME_SHIFT * 1000L) /
            ParakeetMelSpectrogram.SAMPLE_RATE
        val chunkDurationMs = (pcm16kMono.size.toLong() * 1000L) / ParakeetMelSpectrogram.SAMPLE_RATE
        return tokensToTimedWords(
            tokens = tokens,
            idToToken = idToToken,
            frameMs = frameMs.coerceAtLeast(10L),
            chunkOffsetMs = chunkOffsetMs.coerceAtLeast(0L),
            maxEndMs = chunkOffsetMs.coerceAtLeast(0L) + chunkDurationMs,
        )
    }

    private fun decodeChunkToTimedTokens(
        pcm16kMono: FloatArray,
        cancelled: AtomicBoolean,
    ): List<TimedToken> {
        if (cancelled.get() || pcm16kMono.isEmpty()) return emptyList()
        val features = ParakeetMelSpectrogram.extract(pcm16kMono, appendTailPadding = true)
        if (features.frameCount <= 0 || cancelled.get()) return emptyList()

        val encShape = longArrayOf(1L, ParakeetMelSpectrogram.NUM_MEL_BINS.toLong(), features.frameCount.toLong())
        val lenShape = longArrayOf(1L)
        val encOutFlat: FloatArray
        val encDim: Int
        val encFrames: Int

        val realLen = longArrayOf(features.realFrameCount.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), encShape).use { audioTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(realLen), lenShape).use { lenTensor ->
                encoder.run(mapOf(encInAudio to audioTensor, encInLen to lenTensor)).use { encRes ->
                    val outTensor = encRes[0] as OnnxTensor
                    val shape = outTensor.info.shape
                    encDim = shape[1].toInt()
                    val tensorFrames = shape[2].toInt()
                    val reportedLen = if (encRes.size() >= 2) {
                        val lenOut = encRes[1] as? OnnxTensor
                        lenOut?.longBuffer?.let { lb -> if (lb.hasRemaining()) lb.get().toInt() else tensorFrames }
                            ?: tensorFrames
                    } else {
                        tensorFrames
                    }
                    encFrames = reportedLen.coerceIn(0, tensorFrames)
                    val fb = outTensor.floatBuffer
                    encOutFlat = FloatArray(fb.remaining())
                    fb.get(encOutFlat)
                }
            }
        }
        if (encFrames <= 0 || cancelled.get()) return emptyList()

        val stateSize = predRnnLayers * 1 * predHidden
        var state0 = FloatArray(stateSize)
        var state1 = FloatArray(stateSize)
        // Discard initial <blk> nextState so token 1 starts from zero LSTM state (NeMo/sherpa).
        var decOut = runDecoderStep(blankId, state0, state1).decOut

        val encFrameSlice = FloatArray(encDim)
        val encFrameShape = longArrayOf(1L, encDim.toLong(), 1L)
        val decFrameShape = longArrayOf(1L, decOut.size.toLong(), 1L)
        val tensorStride = encOutFlat.size / encDim

        return decodeTdtGreedyTimed(
            encFrames = encFrames,
            vocabSize = vocabSize,
            blankId = blankId,
            cancelled = cancelled,
            evalJoinerAtFrame = { frameIdx ->
                for (d in 0 until encDim) {
                    encFrameSlice[d] = encOutFlat[d * tensorStride + frameIdx]
                }
                runJoinerStep(encFrameSlice, encFrameShape, decOut, decFrameShape)
            },
            onEmitToken = { tokenIdx ->
                val nextStep = runDecoderStep(tokenIdx, state0, state1)
                state0 = nextStep.nextState0
                state1 = nextStep.nextState1
                decOut = nextStep.decOut
            },
        )
    }

    private data class DecoderStep(
        val decOut: FloatArray,
        val nextState0: FloatArray,
        val nextState1: FloatArray,
    )

    private fun runDecoderStep(token: Int, state0: FloatArray, state1: FloatArray): DecoderStep {
        val stateShape = longArrayOf(predRnnLayers.toLong(), 1L, predHidden.toLong())
        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(token)), longArrayOf(1L, 1L)).use { tgt ->
            OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(1)), longArrayOf(1L)).use { tgtLen ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state0), stateShape).use { s0 ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(state1), stateShape).use { s1 ->
                        decoder.run(
                            mapOf(
                                decInTargets to tgt,
                                decInLen to tgtLen,
                                decInState0 to s0,
                                decInState1 to s1,
                            ),
                        ).use { res ->
                            val outBuf = (res[0] as OnnxTensor).floatBuffer
                            val outArr = FloatArray(outBuf.remaining()).also { outBuf.get(it) }
                            val ns0Buf = (res[2] as OnnxTensor).floatBuffer
                            val ns0 = FloatArray(ns0Buf.remaining()).also { ns0Buf.get(it) }
                            val ns1Buf = (res[3] as OnnxTensor).floatBuffer
                            val ns1 = FloatArray(ns1Buf.remaining()).also { ns1Buf.get(it) }
                            return DecoderStep(outArr, ns0, ns1)
                        }
                    }
                }
            }
        }
    }

    private fun runJoinerStep(
        encSlice: FloatArray,
        encShape: LongArray,
        decOut: FloatArray,
        decShape: LongArray,
    ): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(encSlice), encShape).use { eTensor ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(decOut), decShape).use { dTensor ->
                joiner.run(mapOf(joinInEnc to eTensor, joinInDec to dTensor)).use { res ->
                    val lb = (res[0] as OnnxTensor).floatBuffer
                    return FloatArray(lb.remaining()).also { lb.get(it) }
                }
            }
        }
    }

    override fun close() {
        try { joiner.close() } catch (_: Throwable) {}
        try { decoder.close() } catch (_: Throwable) {}
        try { encoder.close() } catch (_: Throwable) {}
    }
}
