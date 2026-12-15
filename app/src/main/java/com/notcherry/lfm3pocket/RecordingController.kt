package com.notcherry.lfm3pocket

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executor
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/** Owns one explicitly requested, bounded private PCM recording. Microphone operations stay on its worker. */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves existing Java API.
class RecordingController(
    private val directory: File,
    private val factory: Factory,
    private val permission: BooleanSupplier,
    private val worker: Executor,
    private val ui: Consumer<Runnable>,
    private val listener: Listener,
    maxSamples: Int,
) : AutoCloseable {
    enum class State { IDLE, STARTING, RECORDING, STOPPING, ERROR, CLOSED }

    interface Source : AutoCloseable {
        @Throws(Exception::class)
        fun start()

        /** Non-blocking mono PCM16 samples at 16 kHz. */
        @Throws(Exception::class)
        fun read(samples: ShortArray): Int

        override fun close()
    }

    fun interface Factory {
        @Throws(Exception::class)
        fun open(): Source
    }

    fun interface Listener {
        fun changed(state: State, message: String, completed: File?)
    }

    constructor(
        directory: File,
        factory: Factory,
        permission: BooleanSupplier,
        worker: Executor,
        ui: Consumer<Runnable>,
        listener: Listener,
    ) : this(directory, factory, permission, worker, ui, listener, MAX_SAMPLES)

    @Volatile
    private var state: State = State.IDLE

    @Volatile
    private var stopping: Boolean = false

    @Volatile
    private var discard: Boolean = false

    @Volatile
    private var closed: Boolean = false

    // Guarded by `this`; stopping/discard/closed above are also read
    // unsynchronized on the worker thread, hence @Volatile.
    private var active: Boolean = false
    private var epoch: Long = 0

    /** Monotonic publish id: async UI may drop superseded events; only the latest seq is delivered. */
    private var publishSeq: Long = 0

    private val maxSamples: Int = if (maxSamples <= 0) MAX_SAMPLES else maxSamples

    fun state(): State = state

    fun start(): Boolean {
        val turn: Long
        synchronized(this) {
            if (closed || active) return false
            active = true
            stopping = false
            discard = false
            turn = ++epoch
        }
        publish(turn, State.STARTING, "Starting microphone...", null)
        try {
            worker.execute { capture(turn) }
        } catch (_: RuntimeException) {
            finish(turn, State.ERROR, "Could not schedule recording", null)
        }
        return true
    }

    fun stop() {
        val turn: Long
        synchronized(this) {
            if (!active || closed || stopping) return
            stopping = true
            turn = epoch
        }
        publish(turn, State.STOPPING, "Finishing voice recording...", null)
    }

    fun cancel() {
        val turn: Long
        synchronized(this) {
            if (!active || closed) return
            discard = true
            stopping = true
            turn = epoch
        }
        finish(turn, State.IDLE, "Recording cancelled", null)
    }

    @Synchronized
    override fun close() {
        closed = true
        discard = true
        stopping = true
        state = State.CLOSED
    }

    /**
     * Publish state without holding `this` across the UI/listener callback.
     * Sync UI dispatch (`Runnable::run` in unit tests) must not invert locks with
     * [VoiceListenSession], which re-enters from the listener.
     * A publish sequence number drops superseded async UI events so STOPPING cannot
     * overtake a later IDLE/ERROR after [finish].
     */
    private fun publish(turn: Long, next: State, message: String, file: File?) {
        val seq: Long
        synchronized(this) {
            if (closed || turn != epoch) {
                if (file != null) file.delete()
                return
            }
            // stop() may race finish(): reject STOPPING once the turn is no longer active.
            if (next == State.STOPPING && !active) return
            state = next
            seq = ++publishSeq
        }
        ui.accept(
            Runnable {
                synchronized(this@RecordingController) {
                    if (closed || turn != epoch || seq != publishSeq) {
                        if (file != null) file.delete()
                        return@Runnable
                    }
                }
                listener.changed(next, message, file)
            },
        )
    }

    private fun finish(turn: Long, next: State, message: String, file: File?) {
        synchronized(this) { active = false }
        publish(turn, next, message, file)
    }

    @Synchronized
    private fun superseded(turn: Long): Boolean = turn != epoch

    @Suppress(
        "LongMethod",
        "NestedBlockDepth",
        "ReturnCount",
        "TooGenericExceptionCaught",
    ) // Mechanical conversion; preserves Java control flow/catch.
    private fun capture(turn: Long) {
        var partial: File? = null
        var complete: File? = null
        try {
            if (superseded(turn)) return
            if (stopping) {
                finishIfCurrent(turn, State.IDLE, "Recording cancelled", null)
                return
            }
            if (!permission.asBoolean) {
                throw SecurityException("Microphone permission is unavailable")
            }
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw IOException("Cannot create private recording directory")
            }
            val partialFile = File.createTempFile("voice-", ".partial", directory)
            partial = partialFile
            var count = 0L
            // Nested `use` mirrors the Java try-with-resources: the output
            // closes before the source, and a return inside still closes both.
            factory.open().use { source ->
                RandomAccessFile(partialFile, "rw").use { output ->
                    output.write(ByteArray(44))
                    if (superseded(turn)) return
                    if (stopping) {
                        finishIfCurrent(turn, State.IDLE, "Recording cancelled", null)
                        return
                    }
                    if (!permission.asBoolean) {
                        throw SecurityException("Microphone permission was revoked")
                    }
                    source.start()
                    if (!stopping && !superseded(turn)) {
                        publish(
                            turn,
                            State.RECORDING,
                            "Recording voice input. Tap Stop recording when finished.",
                            null,
                        )
                    }
                    val samples = ShortArray(4096)
                    val pcm = ByteArray(samples.size * 2)
                    val deadline = System.nanoTime() + (maxSamples.toLong() * 1_000_000_000L) / RATE
                    while (!stopping) {
                        if (superseded(turn)) return
                        if (!permission.asBoolean) {
                            throw SecurityException("Microphone permission was revoked")
                        }
                        var n = source.read(samples)
                        if (superseded(turn)) return
                        if (n < 0 || n > samples.size) {
                            throw IOException("Microphone read failed: " + n)
                        }
                        if (n == 0) {
                            Thread.sleep(10)
                        } else {
                            n = minOf(n.toLong(), maxSamples - count).toInt()
                            for (i in 0 until n) {
                                pcm[i * 2] = samples[i].toByte()
                                pcm[i * 2 + 1] = (samples[i].toInt() shr 8).toByte()
                            }
                            output.write(pcm, 0, n * 2)
                            count += n
                        }
                        if (count >= maxSamples || System.nanoTime() >= deadline) stop()
                    }
                    if (superseded(turn)) return
                    if (discard) {
                        finishIfCurrent(turn, State.IDLE, "Recording cancelled", null)
                        return
                    }
                    if (!permission.asBoolean) {
                        throw SecurityException("Microphone permission was revoked")
                    }
                    if (count < MIN_SAMPLES) {
                        throw IOException("Recording was too short; try again")
                    }
                    writeHeader(output, count * 2)
                    output.fd.sync()
                }
            }
            if (superseded(turn)) return
            if (discard) {
                finishIfCurrent(turn, State.IDLE, "Recording cancelled", null)
                return
            }
            val completeFile = File(directory, partialFile.name.replace(".partial", ".wav"))
            complete = completeFile
            Files.move(partialFile.toPath(), completeFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
            finishIfCurrent(
                turn,
                State.IDLE,
                "Voice recording attached. Add a question and press Send.",
                completeFile,
            )
            complete = null // Listener owns this completed private file.
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            if (!superseded(turn)) {
                finishIfCurrent(turn, State.ERROR, "Voice recording failed: " + e.message, null)
            }
        } finally {
            if (partial != null) partial.delete()
            if (complete != null) complete.delete()
        }
    }

    private fun finishIfCurrent(turn: Long, next: State, message: String, file: File?) {
        if (superseded(turn)) return
        finish(turn, next, message, file)
    }

    companion object {
        private const val RATE = 16000
        private const val MIN_SAMPLES = RATE / 4
        private const val MAX_SAMPLES = RATE * 60

        @Throws(IOException::class)
        private fun writeHeader(out: RandomAccessFile, bytes: Long) {
            out.seek(0)
            out.writeBytes("RIFF")
            le(out, bytes + 36, 4)
            out.writeBytes("WAVEfmt ")
            le(out, 16, 4)
            le(out, 1, 2)
            le(out, 1, 2)
            le(out, RATE.toLong(), 4)
            le(out, (RATE * 2).toLong(), 4)
            le(out, 2, 2)
            le(out, 16, 2)
            out.writeBytes("data")
            le(out, bytes, 4)
        }

        @Throws(IOException::class)
        private fun le(out: RandomAccessFile, value: Long, bytes: Int) {
            for (i in 0 until bytes) {
                out.write((value shr (8 * i)).toInt() and 255)
            }
        }
    }
}
