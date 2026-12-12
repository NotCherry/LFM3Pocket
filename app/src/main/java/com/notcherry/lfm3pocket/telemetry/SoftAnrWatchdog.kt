package com.notcherry.lfm3pocket.telemetry

import android.os.Debug
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight foreground main-thread soft-ANR watchdog (ADR 0067).
 *
 * Posts a heartbeat to the main looper every {@code checkIntervalMs} while the app is foregrounded.
 * If the main thread fails to process the heartbeat within {@code stallThresholdMs} (and no
 * debugger is attached), captures the main-thread stack trace and invokes {@code onStallDetected}
 * once per stall episode.
 */
class SoftAnrWatchdog(
    private val checkIntervalMs: Long = 2_000L,
    private val stallThresholdMs: Long = 4_500L,
    private val postToMain: (Runnable) -> Boolean = { r -> Handler(Looper.getMainLooper()).post(r) },
    private val mainThreadStackSupplier: () -> String = { formatMainThreadStack() },
    private val isDebuggerAttached: () -> Boolean = {
        try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        } catch (_: Throwable) {
            false
        }
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onStallDetected: (stalledMs: Long, mainStack: String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val foregrounded = AtomicBoolean(false)
    private val lastTickMs = AtomicLong(0L)
    private val pendingPostedAtMs = AtomicLong(0L)
    private val reportedForCurrentStall = AtomicBoolean(false)
    @Volatile private var workerThread: Thread? = null

    fun setForegrounded(isForeground: Boolean) {
        foregrounded.set(isForeground)
        if (isForeground) {
            val now = clockMs()
            lastTickMs.set(now)
            pendingPostedAtMs.set(0L)
            reportedForCurrentStall.set(false)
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
        running.set(false)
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
                    postToMain(Runnable {
                        lastTickMs.set(clockMs())
                        pendingPostedAtMs.set(0L)
                        reportedForCurrentStall.set(false)
                    })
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
            } catch (_: Throwable) {
                // Watchdog callback must never crash the daemon thread.
            }
        }
    }

    private fun runLoop() {
        while (running.get()) {
            try {
                Thread.sleep(checkIntervalMs)
                stepOnce()
            } catch (_: InterruptedException) {
                if (!running.get()) break
            } catch (_: Throwable) {
                // Never terminate watchdog loop on transient error.
            }
        }
    }

    companion object {
        fun formatMainThreadStack(): String {
            return try {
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
}
