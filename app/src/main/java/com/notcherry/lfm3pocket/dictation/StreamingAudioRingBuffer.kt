package com.notcherry.lfm3pocket.dictation

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free single-producer / single-consumer circular float ring buffer for live 16 kHz audio.
 *
 * The audio capture thread (`hanami-dictation-rec`) pushes normalized float samples without ever
 * blocking on ML inference. If live inference falls behind (e.g., thermal throttling), incoming
 * live-preview samples are dropped cleanly while the archival WAV recording remains 100% lossless.
 *
 * Dropped sample counts are tracked both cumulatively ([droppedCount]) and incrementally via
 * [popWithGap] so downstream live consumers can advance their timeline cursors in lockstep with
 * the archival WAV and mark dropped sessions for full offline re-transcription.
 */
class StreamingAudioRingBuffer(
    capacitySamples: Int = DEFAULT_CAPACITY_SAMPLES,
) {
    companion object {
        /** 10.0 seconds @ 16 kHz (~625 KiB) so cold ONNX session open never drops opening speech. */
        const val DEFAULT_CAPACITY_SAMPLES = 160_000
    }

    data class PopResult(
        val samplesRead: Int,
        /** Samples dropped due to overflow since the previous [popWithGap] call. */
        val droppedBeforeRead: Long,
    )

    private val capacity: Int = capacitySamples.coerceAtLeast(1_024)
    private val buffer = FloatArray(capacity)
    private val writePos = AtomicLong(0L)
    private val readPos = AtomicLong(0L)
    private val droppedSamples = AtomicLong(0L)
    private val unreportedDropped = AtomicLong(0L)
    private val closed = AtomicInteger(0)

    fun availableToRead(): Int = (writePos.get() - readPos.get()).toInt().coerceIn(0, capacity)

    fun droppedCount(): Long = droppedSamples.get()

    fun isClosed(): Boolean = closed.get() != 0

    fun markClosed() {
        closed.set(1)
    }

    fun reset() {
        readPos.set(0L)
        writePos.set(0L)
        droppedSamples.set(0L)
        unreportedDropped.set(0L)
        closed.set(0)
    }

    /**
     * Non-blocking push from the audio capture thread (`ShortArray` PCM16 -> normalized `[-1, 1]`).
     * Never blocks; excess samples beyond free capacity are counted in [droppedCount].
     */
    fun pushPcm16(pcm: ShortArray, count: Int): Int {
        if (count <= 0 || closed.get() != 0) return 0
        val n = count.coerceAtMost(pcm.size)
        val r = readPos.get()
        val w = writePos.get()
        val free = (capacity - (w - r)).toInt().coerceIn(0, capacity)
        val toWrite = minOf(n, free)
        if (toWrite < n) {
            val dropped = (n - toWrite).toLong()
            droppedSamples.addAndGet(dropped)
            unreportedDropped.addAndGet(dropped)
        }
        var idx = (w % capacity).toInt()
        for (i in 0 until toWrite) {
            buffer[idx] = (pcm[i] / 32768f).coerceIn(-1f, 1f)
            idx++
            if (idx == capacity) idx = 0
        }
        if (toWrite > 0) {
            writePos.lazySet(w + toWrite)
        }
        return toWrite
    }

    /** Non-blocking push of already-normalized float samples (useful for tests & DSP pipelines). */
    fun pushFloats(samples: FloatArray, count: Int = samples.size): Int {
        if (count <= 0 || closed.get() != 0) return 0
        val n = count.coerceAtMost(samples.size)
        val r = readPos.get()
        val w = writePos.get()
        val free = (capacity - (w - r)).toInt().coerceIn(0, capacity)
        val toWrite = minOf(n, free)
        if (toWrite < n) {
            val dropped = (n - toWrite).toLong()
            droppedSamples.addAndGet(dropped)
            unreportedDropped.addAndGet(dropped)
        }
        var idx = (w % capacity).toInt()
        for (i in 0 until toWrite) {
            buffer[idx] = samples[i]
            idx++
            if (idx == capacity) idx = 0
        }
        if (toWrite > 0) {
            writePos.lazySet(w + toWrite)
        }
        return toWrite
    }

    /**
     * Consumer-thread pop into [dst], returning up to [maxCount] samples.
     * Never blocks; returns `0` if empty.
     */
    fun pop(dst: FloatArray, maxCount: Int = dst.size): Int =
        popWithGap(dst, maxCount).samplesRead

    /**
     * Consumer-thread pop into [dst] that also returns the number of overflow-dropped samples
     * since the previous pop so callers can advance timeline cursors accurately.
     */
    fun popWithGap(dst: FloatArray, maxCount: Int = dst.size): PopResult {
        val gap = unreportedDropped.getAndSet(0L)
        val limit = maxCount.coerceAtMost(dst.size)
        if (limit <= 0) return PopResult(0, gap)
        val r = readPos.get()
        val w = writePos.get()
        val avail = (w - r).toInt().coerceIn(0, capacity)
        val toRead = minOf(limit, avail)
        if (toRead <= 0) return PopResult(0, gap)
        var idx = (r % capacity).toInt()
        for (i in 0 until toRead) {
            dst[i] = buffer[idx]
            idx++
            if (idx == capacity) idx = 0
        }
        readPos.lazySet(r + toRead)
        return PopResult(toRead, gap)
    }
}
