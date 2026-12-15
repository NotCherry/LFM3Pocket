package com.notcherry.lfm3pocket

import java.util.concurrent.Executor
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/** Owns one explicitly requested PCM playback session with injectable AudioTrack and audio focus. */
class PlaybackController(
    private val factory: Factory,
    private val requestFocus: BooleanSupplier,
    private val abandonFocus: Runnable,
    private val worker: Executor,
    private val ui: Consumer<Runnable>,
    private val listener: Listener,
) : AutoCloseable {
    enum class State { IDLE, STARTING, PLAYING, STOPPING, ERROR, CLOSED }

    interface Track : AutoCloseable {
        @Throws(Exception::class)
        fun start(sampleRateHz: Int, channels: Int, bitsPerSample: Int)

        @Throws(Exception::class)
        fun write(interleavedLittleEndianPcm: ByteArray)

        /** Wait for buffered PCM to play out naturally before closing. */
        @Throws(Exception::class)
        fun drain() {
        }

        fun stop()

        override fun close()
    }

    fun interface Factory {
        @Throws(Exception::class)
        fun open(): Track
    }

    fun interface Listener {
        fun changed(state: State, message: String)
    }

    @Volatile
    private var state: State = State.IDLE

    @Volatile
    private var stopping: Boolean = false

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var activeTrack: Track? = null

    // Guarded by `this`; stopping/closed/activeTrack above are also read
    // unsynchronized on the worker thread, hence @Volatile.
    private var active: Boolean = false
    private var epoch: Long = 0

    fun state(): State = state

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java control flow.
    @Synchronized
    fun play(pcm16le: ByteArray?, sampleRateHz: Int, channels: Int, bitsPerSample: Int): Boolean {
        if (closed || active) return false
        if (pcm16le == null || pcm16le.isEmpty() || (pcm16le.size % 2) != 0) return false
        if (sampleRateHz < 8000 || channels != 1 || bitsPerSample != 16) return false
        active = true
        stopping = false
        val turn = ++epoch
        val copy = pcm16le.clone()
        publish(turn, State.STARTING, "Starting spoken response...")
        try {
            worker.execute { play(turn, copy, sampleRateHz, channels, bitsPerSample) }
        } catch (_: RuntimeException) {
            finish(turn, State.ERROR, "Could not schedule spoken playback")
        }
        return true
    }

    @Synchronized
    fun stop() {
        if (!active || closed || stopping) return
        stopping = true
        publish(epoch, State.STOPPING, "Stopping spoken response...")
        val current = activeTrack
        if (current != null) {
            try {
                current.stop()
            } catch (_: RuntimeException) {
            }
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        stopping = true
        state = State.CLOSED
        val current = activeTrack
        if (current != null) {
            try {
                current.stop()
            } catch (_: RuntimeException) {
            }
        }
    }

    // Unlike RecordingController.publish, the UI dispatch (and, with a
    // synchronous UI executor, the listener itself) runs while holding
    // `this`, exactly as in the Java original; the epoch re-check inside
    // the runnable re-enters the same monitor.
    @Synchronized
    private fun publish(turn: Long, next: State, message: String) {
        if (closed || turn != epoch) return
        state = next
        ui.accept(
            Runnable {
                synchronized(this@PlaybackController) {
                    if (closed || turn != epoch) return@Runnable
                }
                listener.changed(next, message)
            },
        )
    }

    @Synchronized
    private fun finish(turn: Long, next: State, message: String) {
        active = false
        publish(turn, next, message)
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught") // Mechanical conversion; preserves Java control flow/catch.
    private fun play(turn: Long, pcm: ByteArray, sampleRateHz: Int, channels: Int, bitsPerSample: Int) {
        var focusHeld = false
        var aborted = false
        var track: Track? = null
        try {
            if (stopping) {
                aborted = true
                finish(turn, State.IDLE, "Spoken response cancelled")
                return
            }
            if (!requestFocus.asBoolean) {
                throw IllegalStateException("Audio focus was denied")
            }
            focusHeld = true
            if (stopping) {
                aborted = true
                finish(turn, State.IDLE, "Spoken response cancelled")
                return
            }
            val opened = factory.open()
            track = opened
            activeTrack = opened
            opened.start(sampleRateHz, channels, bitsPerSample)
            if (!stopping) {
                publish(turn, State.PLAYING, "Playing spoken response. Tap Stop speech when finished.")
            }
            val chunk = 4096
            var offset = 0
            while (offset < pcm.size && !stopping) {
                val n = minOf(chunk, pcm.size - offset)
                val piece = ByteArray(n)
                System.arraycopy(pcm, offset, piece, 0, n)
                opened.write(piece)
                offset += chunk
            }
            if (!stopping) {
                opened.drain()
            }
            if (stopping) {
                aborted = true
                finish(turn, State.IDLE, "Spoken response stopped.")
            } else {
                finish(turn, State.IDLE, "Spoken response finished.")
            }
        } catch (e: Exception) {
            aborted = true
            if (e is InterruptedException) Thread.currentThread().interrupt()
            finish(turn, State.ERROR, "Spoken playback failed: " + e.message)
        } finally {
            activeTrack = null
            val current = track
            if (current != null) {
                if (aborted || stopping) {
                    try {
                        current.stop()
                    } catch (_: RuntimeException) {
                    }
                }
                try {
                    current.close()
                } catch (_: RuntimeException) {
                }
            }
            if (focusHeld) {
                try {
                    abandonFocus.run()
                } catch (_: RuntimeException) {
                }
            }
        }
    }
}
