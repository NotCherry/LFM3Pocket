package com.notcherry.lfm3pocket.dictation

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free single-producer / single-consumer circular float ring buffer for live 16 kHz audio.
 *
 * The audio capture thread (`hanami-dictation-rec`) pushes normalized float samples without ever
 * blocking on ML inference. If live inference falls behind (e.g., thermal throttling), incoming
 * live-preview samples are dropped cleanly while the archival WAV recording remains 100% lossless.
 */
class StreamingAudioRingBuffer(
    capacitySamples: Int = DEFAULT_CAPACITY_SAMPLES,
) {
    companion object {
        /** 4.0 seconds @ 16 kHz (power-of-2-friendly circular capacity). */
        const val DEFAULT_CAPACITY_SAMPLES = 64_000
    }

    private val capacity: Int = capacitySamples.coerceAtLeast(1_024)
    private val buffer = FloatArray(capacity)
    private val writePos = AtomicLong(0L)
    private val readPos = AtomicLong(0L)
    private val droppedSamples = AtomicLong(0L)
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
        closed.set(0)
    }

    /**
     * Non-blocking push from the audio capture thread. Converts PCM16 shorts into `[-1, 1]`
     * floats and writes up to free space; drops excess samples instead of blocking.
     */
    fun pushPcm16(samples: ShortArray, count: Int): Int {
        if (count <= 0 || closed.get() != 0) return 0
        val w = writePos.get()
        val r = readPos.get()
        val free = (capacity - (w - r).toInt()).coerceAtLeast(0)
        val toWrite = minOf(count, free)
        if (toWrite < count) {
            droppedSamples.addAndGet((count - toWrite).toLong())
        }
        var idx = (w % capacity).toInt()
        for (i in 0 until toWrite) {
            buffer[idx] = (samples[i] / 32768f).coerceIn(-1f, 1f)
            idx++
            if (idx == capacity) idx = 0
        }
        writePos.lazySet(w + toWrite)
        return toWrite
    }

    /** Non-blocking float push (used by tests and pre-converted sources). */
    fun pushFloats(samples: FloatArray, count: Int = samples.size): Int {
        if (count <= 0 || closed.get() != 0) return 0
        val w = writePos.get()
        val r = readPos.get()
        val free = (capacity - (w - r).toInt()).coerceAtLeast(0)
        val toWrite = minOf(count, free)
        if (toWrite < count) {
            droppedSamples.addAndGet((count - toWrite).toLong())
        }
        var idx = (w % capacity).toInt()
        for (i in 0 until toWrite) {
            buffer[idx] = samples[i]
            idx++
            if (idx == capacity) idx = 0
        }
        writePos.lazySet(w + toWrite)
        return toWrite
    }

    /**
     * Reads up to [dest.size] samples into [dest], returning the number of samples read.
     */
    fun pop(dest: FloatArray, maxCount: Int = dest.size): Int {
        val r = readPos.get()
        val w = writePos.get()
        val avail = (w - r).toInt().coerceAtLeast(0)
        val toRead = minOf(avail, maxCount, dest.size)
        if (toRead <= 0) return 0
        var idx = (r % capacity).toInt()
        for (i in 0 until toRead) {
            dest[i] = buffer[idx]
            idx++
            if (idx == capacity) idx = 0
        }
        readPos.lazySet(r + toRead)
        return toRead
    }
}
