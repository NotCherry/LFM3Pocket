package com.notcherry.lfm3pocket.telemetry

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground main-thread soft-ANR watchdog (ADR 0068).
 *
 * - Parks cleanly via {@code Object.wait()} whenever the app is backgrounded (zero background
 *   battery wakeups during foreground services or long downloads).
 * - Uses monotonic {@link SystemClock#uptimeMillis()} so wall-clock / NTP adjustments never
 *   trigger false stalls.
 * - Suppressed when a debugger is attached.
 */
class SoftAnrWatchdog(
    private val checkIntervalMs: Long = 2_000L,
    private val stallThresholdMs: Long = 4_500L,
    private val postToMain: ((Runnable) -> Boolean)? = null,
    private val mainThreadStackSupplier: () -> String = { formatMainThreadStack() },
    private val isDebuggerAttached: () -> Boolean = {
        try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        } catch (_: Throwable) {
            false
        }
    },
    private val clockMs: () -> Long = SystemClock::uptimeMillis,
    private val onStallDetected: (stalledMs: Long, mainStack: String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val foregrounded = AtomicBoolean(false)
    private val pendingPostedAtMs = AtomicLong(0L)
    private val reportedForCurrentStall = AtomicBoolean(false)
    private val parkLock = Object()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var workerThread: Thread? = null

    fun setForegrounded(isForeground: Boolean) {
        synchronized(parkLock) {
            foregrounded.set(isForeground)
            pendingPostedAtMs.set(0L)
            reportedForCurrentStall.set(false)
            if (isForeground) {
                parkLock.notifyAll()
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val t = Thread({ runLoop() }, "hanami-anr-watchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
        workerThread = t
        t.start()
    }

    fun stop() {
        synchronized(parkLock) {
            running.set(false)
            parkLock.notifyAll()
        }
        workerThread?.interrupt()
        workerThread = null
    }

    /** Single deterministic tick exposed for JVM unit tests without sleeping. */
    internal fun stepOnce() {
        if (!foregrounded.get() || isDebuggerAttached()) {
            pendingPostedAtMs.set(0L)
            reportedForCurrentStall.set(false)
            return
        }
        val now = clockMs()
        val pendingAt = pendingPostedAtMs.get()
        if (pendingAt == 0L) {
            if (pendingPostedAtMs.compareAndSet(0L, now)) {
                val posted = try {
                    val tick = Runnable {
                        pendingPostedAtMs.set(0L)
                        reportedForCurrentStall.set(false)
                    }
                    postToMain?.invoke(tick) ?: mainHandler.post(tick)
                } catch (_: Throwable) {
                    false
                }
                if (!posted) {
                    pendingPostedAtMs.set(0L)
                }
            }
            return
        }
        val elapsed = now - pendingAt
        if (elapsed >= stallThresholdMs && reportedForCurrentStall.compareAndSet(false, true)) {
            val stack = try {
                mainThreadStackSupplier()
            } catch (_: Throwable) {
                "(stack unavailable)"
            }
            try {
                onStallDetected(elapsed, stack)
            } catch (_: Throwable) {}
        }
    }

    private fun runLoop() {
        while (running.get()) {
            try {
                synchronized(parkLock) {
                    while (running.get() && !foregrounded.get()) {
                        parkLock.wait()
                    }
                    if (!running.get()) return
                    parkLock.wait(checkIntervalMs)
                }
                if (running.get() && foregrounded.get()) {
                    stepOnce()
                }
            } catch (_: InterruptedException) {
                if (!running.get()) break
            } catch (_: Throwable) {}
        }
    }

    companion object {
        fun formatMainThreadStack(): String = try {
            val mainThread = Looper.getMainLooper().thread
            val frames = mainThread.stackTrace
            val sb = StringBuilder()
            sb.append("main thread state=").append(mainThread.state).append('\n')
            for (frame in frames.take(40)) {
                sb.append("  at ").append(frame).append('\n')
            }
            sb.toString()
        } catch (_: Throwable) {
            "(main thread stack unavailable)"
        }
    }
}
