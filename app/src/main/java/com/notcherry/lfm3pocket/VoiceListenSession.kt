package com.notcherry.lfm3pocket

import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * Timed or PTT-bound listen windows for voice actions. Owns a dedicated [RecordingController]
 * with a tighter sample cap than chat capture.
 *
 * Lock ordering: never call into [RecordingController] while holding `this`.
 * Controllers may publish listeners synchronously (tests use `Runnable::run`), and those
 * listeners re-enter [onRecording] which synchronizes on this session.
 */
class VoiceListenSession(
    directory: File,
    factory: RecordingController.Factory,
    permission: BooleanSupplier,
    worker: Executor,
    ui: Consumer<Runnable>,
    private val timeoutExecutor: ScheduledExecutorService,
    private val listener: Listener,
    maxSamples: Int,
) : AutoCloseable {
    enum class State { IDLE, LISTENING, READY, CANCELLED, TIMEOUT, ERROR }

    interface Listener {
        fun changed(state: State, message: String?)
        fun wavReady(wav: File)
    }

    private val timeout = AtomicReference<ScheduledFuture<*>?>()

    @Volatile
    private var currentState: State = State.IDLE

    @Volatile
    private var closed: Boolean = false

    private val controller: RecordingController = RecordingController(
        directory,
        factory,
        permission,
        worker,
        ui,
        { recState, message, completed -> onRecording(recState, message, completed) },
        maxSamples,
    )

    fun state(): State = currentState

    /** Start an automatic timed listen (shade Talk). */
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java control flow.
    fun startTimed(timeoutMs: Int): Boolean {
        synchronized(this) {
            if (closed || currentState == State.LISTENING) return false
            cancelTimeout()
            set(State.LISTENING, "Listening…")
        }
        if (!controller.start()) {
            synchronized(this) {
                if (currentState == State.LISTENING) set(State.ERROR, "Could not start microphone")
            }
            return false
        }
        // cancel()/close() may have raced between releasing `this` and controller.start().
        val keep: Boolean
        synchronized(this) {
            keep = !closed && currentState == State.LISTENING
        }
        if (!keep) {
            controller.cancel()
            return false
        }
        if (timeoutMs > 0) scheduleTimeout(timeoutMs)
        return true
    }

    /** PTT press — manual stop ends the utterance. */
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java control flow.
    fun startPtt(): Boolean {
        synchronized(this) {
            if (closed || currentState == State.LISTENING) return false
            cancelTimeout()
            set(State.LISTENING, "Listening…")
        }
        if (!controller.start()) {
            synchronized(this) {
                if (currentState == State.LISTENING) set(State.ERROR, "Could not start microphone")
            }
            return false
        }
        val keep: Boolean
        synchronized(this) {
            keep = !closed && currentState == State.LISTENING
        }
        if (!keep) {
            controller.cancel()
            return false
        }
        return true
    }

    fun stopPtt() {
        val shouldStop: Boolean
        synchronized(this) {
            shouldStop = (currentState == State.LISTENING)
        }
        if (shouldStop) {
            controller.stop()
        }
    }

    fun cancel(reason: String?) {
        val shouldCancel: Boolean
        val msg = reason ?: "Cancelled"
        synchronized(this) {
            cancelTimeout()
            shouldCancel = (currentState == State.LISTENING)
            // Apply caller reason before controller.cancel() so sync UI onRecording(IDLE)
            // does not overwrite CANCELLED with "Recording cancelled".
            if (shouldCancel) {
                set(State.CANCELLED, msg)
            }
        }
        if (shouldCancel) {
            controller.cancel()
        }
    }

    override fun close() {
        synchronized(this) {
            closed = true
            cancelTimeout()
            val wasListening = (currentState == State.LISTENING)
            if (wasListening) set(State.CANCELLED, "Closed")
        }
        controller.close()
    }

    private fun scheduleTimeout(timeoutMs: Int) {
        val task = timeoutExecutor.schedule(
            Runnable {
                synchronized(this@VoiceListenSession) {
                    if (currentState != State.LISTENING) return@Runnable
                    currentState = State.TIMEOUT
                }
                controller.stop()
                synchronized(this@VoiceListenSession) {
                    if (currentState == State.TIMEOUT) {
                        listener.changed(State.TIMEOUT, "Listen timed out")
                    }
                }
            },
            timeoutMs.toLong(),
            TimeUnit.MILLISECONDS,
        )
        timeout.set(task)
    }

    private fun cancelTimeout() {
        val task = timeout.getAndSet(null)
        task?.cancel(false)
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java control flow.
    private fun onRecording(recState: RecordingController.State?, message: String?, completed: File?) {
        synchronized(this) {
            if (closed) {
                completed?.delete()
                return
            }
            if (recState == RecordingController.State.RECORDING) {
                // Already LISTENING from startTimed/startPtt — do not re-notify (VoiceActionRuntime
                // treats every LISTENING callback as policyListenStarted / a listen restart).
                if (currentState == State.LISTENING) return
                if (currentState != State.TIMEOUT && currentState != State.CANCELLED) {
                    set(State.LISTENING, "Listening…")
                }
                return
            }
            if (recState == RecordingController.State.STOPPING) {
                if (currentState == State.LISTENING) {
                    listener.changed(State.LISTENING, "Finishing listening…")
                }
                return
            }
            if (recState == RecordingController.State.ERROR) {
                cancelTimeout()
                completed?.delete()
                if (currentState != State.TIMEOUT && currentState != State.CANCELLED) {
                    set(State.ERROR, message)
                }
                return
            }
            if (recState == RecordingController.State.IDLE && completed != null && completed.isFile) {
                cancelTimeout()
                if (currentState == State.TIMEOUT) {
                    completed.delete()
                    listener.changed(State.TIMEOUT, "Listen timed out")
                    currentState = State.IDLE
                    return
                }
                if (currentState == State.CANCELLED) {
                    completed.delete()
                    currentState = State.IDLE
                    return
                }
                currentState = State.READY
                listener.changed(State.READY, "Capture ready")
                currentState = State.IDLE
                listener.changed(State.IDLE, "Idle")
                listener.wavReady(completed)
                return
            }
            if (recState == RecordingController.State.IDLE) {
                cancelTimeout()
                completed?.delete()
                if (currentState == State.TIMEOUT) {
                    listener.changed(State.TIMEOUT, "Listen timed out")
                    currentState = State.IDLE
                    return
                }
                // Prefer an already-applied cancel/close reason over the controller's generic message.
                if (currentState == State.LISTENING) set(State.CANCELLED, message)
            }
        }
    }

    private fun set(next: State, message: String?) {
        currentState = next
        listener.changed(next, message)
    }
}
