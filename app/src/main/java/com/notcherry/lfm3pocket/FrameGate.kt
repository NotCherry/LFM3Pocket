package com.notcherry.lfm3pocket

import kotlin.math.abs

/** Packed luma plane (row-major, no stride) fed to [FrameGate]. Values 0..255. */
data class LumaFrame(val width: Int, val height: Int, val luma: ByteArray) {
    init {
        require(width > 0 && height > 0) { "frame dimensions must be positive" }
        require(luma.size == width * height) { "luma must hold width*height bytes" }
    }

    fun at(x: Int, y: Int): Int = luma[y * width + x].toInt() and 0xFF

    override fun equals(other: Any?): Boolean =
        other is LumaFrame && width == other.width && height == other.height &&
            luma.contentEquals(other.luma)

    override fun hashCode(): Int = 31 * (31 * width + height) + luma.contentHashCode()
}

enum class FrameHint { SCENE, DOCUMENT, TEXT }

data class FrameMetrics(
    val meanLuma: Double,
    val sharpness: Double,
    val edgeDensity: Double,
    val brightFraction: Double,
    val dHash: Long,
    val motion: Double,
    val hint: FrameHint,
)

enum class FrameGateReject { TOO_DARK, TOO_BRIGHT, BLURRY, MOVING, UNCHANGED, RATE_LIMITED }

data class FrameGateEvent(
    val metrics: FrameMetrics,
    val atMs: Long,
    val coalesced: Boolean,
    val stableFrames: Int,
)

sealed class FrameGateDecision {
    data class Emit(val event: FrameGateEvent) : FrameGateDecision()
    data class Reject(val reason: FrameGateReject, val metrics: FrameMetrics) : FrameGateDecision()
}

data class FrameGateConfig(
    val minMeanLuma: Double = 24.0,
    val maxMeanLuma: Double = 235.0,
    val minSharpness: Double = 60.0,
    val maxMotion: Double = 6.0,
    val stableFramesRequired: Int = 3,
    val sceneChangeHamming: Int = 10,
    val minIntervalMs: Long = 1_500L,
) {
    init {
        require(stableFramesRequired >= 1)
        require(sceneChangeHamming in 1..64)
        require(minIntervalMs >= 0)
    }
}

/**
 * Deterministic keyframe gate for Mirage perception (issue #583 PR2).
 * Pure logic: no Android types, clock injected per frame. Emits only when a
 * sharp, well-exposed scene has been stable for N frames and differs from the
 * last emitted scene (dHash), rate-limited with coalescing: a scene change
 * inside the rate-limit window is remembered and emitted on the first stable
 * frame after the window, even if the hash no longer moves.
 */
class FrameGate(private val config: FrameGateConfig = FrameGateConfig()) {
    private var previousThumb: IntArray? = null
    private var stableCount: Int = 0
    private var lastEmittedHash: Long? = null
    private var lastEmitMs: Long = Long.MIN_VALUE / 2
    private var pendingHash: Long? = null

    var framesSeen: Long = 0
        private set
    var eventsEmitted: Long = 0
        private set

    fun reset() {
        previousThumb = null
        stableCount = 0
        lastEmittedHash = null
        lastEmitMs = Long.MIN_VALUE / 2
        pendingHash = null
    }

    @Suppress("ReturnCount") // Gate state machine: one return per reject reason.
    fun evaluate(frame: LumaFrame, nowMs: Long): FrameGateDecision {
        framesSeen++
        val metrics = measure(frame)
        previousThumb = thumbnail(frame)
        if (metrics.meanLuma < config.minMeanLuma) return reject(FrameGateReject.TOO_DARK, metrics)
        if (metrics.meanLuma > config.maxMeanLuma) return reject(FrameGateReject.TOO_BRIGHT, metrics)
        if (metrics.sharpness < config.minSharpness) return reject(FrameGateReject.BLURRY, metrics)
        if (metrics.motion > config.maxMotion) {
            stableCount = 0
            return reject(FrameGateReject.MOVING, metrics)
        }
        stableCount++
        if (stableCount < config.stableFramesRequired) {
            return reject(FrameGateReject.MOVING, metrics)
        }
        val changed = lastEmittedHash?.let {
            hamming(it, metrics.dHash) >= config.sceneChangeHamming
        } ?: true
        val pending = pendingHash?.let { hamming(it, metrics.dHash) < config.sceneChangeHamming }
            ?: false
        if (!changed && !pending) return reject(FrameGateReject.UNCHANGED, metrics)
        if (nowMs - lastEmitMs < config.minIntervalMs) {
            pendingHash = metrics.dHash
            return reject(FrameGateReject.RATE_LIMITED, metrics)
        }
        val coalesced = pendingHash != null
        pendingHash = null
        lastEmittedHash = metrics.dHash
        lastEmitMs = nowMs
        eventsEmitted++
        return FrameGateDecision.Emit(FrameGateEvent(metrics, nowMs, coalesced, stableCount))
    }

    private fun reject(reason: FrameGateReject, metrics: FrameMetrics): FrameGateDecision {
        if (reason == FrameGateReject.TOO_DARK || reason == FrameGateReject.TOO_BRIGHT ||
            reason == FrameGateReject.BLURRY
        ) {
            stableCount = 0
        }
        return FrameGateDecision.Reject(reason, metrics)
    }

    internal fun measure(frame: LumaFrame): FrameMetrics {
        var sum = 0L
        var bright = 0
        for (b in frame.luma) {
            val v = b.toInt() and 0xFF
            sum += v
            if (v >= 200) bright++
        }
        val mean = sum.toDouble() / frame.luma.size
        // Laplacian variance + edge density on a step-2 grid: cheap and stable.
        var lapSum = 0.0
        var lapSq = 0.0
        var edges = 0
        var samples = 0
        var y = 2
        while (y < frame.height - 2) {
            var x = 2
            while (x < frame.width - 2) {
                val c = frame.at(x, y)
                val lap = (frame.at(x - 2, y) + frame.at(x + 2, y) +
                    frame.at(x, y - 2) + frame.at(x, y + 2) - 4 * c).toDouble()
                lapSum += lap
                lapSq += lap * lap
                if (abs(frame.at(x + 2, y) - c) > 32 || abs(frame.at(x, y + 2) - c) > 32) edges++
                samples++
                x += 2
            }
            y += 2
        }
        val sharpness = if (samples > 0) {
            val m = lapSum / samples
            (lapSq / samples - m * m).coerceAtLeast(0.0)
        } else {
            0.0
        }
        val edgeDensity = if (samples > 0) edges.toDouble() / samples else 0.0
        val brightFraction = bright.toDouble() / frame.luma.size
        val hint = when {
            brightFraction > 0.45 && edgeDensity > 0.08 -> FrameHint.DOCUMENT
            edgeDensity > 0.16 -> FrameHint.TEXT
            else -> FrameHint.SCENE
        }
        return FrameMetrics(
            meanLuma = mean,
            sharpness = sharpness,
            edgeDensity = edgeDensity,
            brightFraction = brightFraction,
            dHash = dHash(frame),
            motion = motion(frame),
            hint = hint,
        )
    }

    @Suppress("ReturnCount")
    private fun motion(frame: LumaFrame): Double {
        val prev = previousThumb ?: return 0.0
        val thumb = thumbnail(frame)
        if (thumb.size != prev.size) return Double.MAX_VALUE
        var diff = 0L
        for (i in thumb.indices) diff += abs(thumb[i] - prev[i])
        return diff.toDouble() / thumb.size
    }

    companion object {
        const val THUMB_W = 32
        const val THUMB_H = 24

        fun thumbnail(frame: LumaFrame): IntArray {
            val out = IntArray(THUMB_W * THUMB_H)
            for (ty in 0 until THUMB_H) {
                val sy = (ty * frame.height) / THUMB_H
                for (tx in 0 until THUMB_W) {
                    out[ty * THUMB_W + tx] = frame.at((tx * frame.width) / THUMB_W, sy)
                }
            }
            return out
        }

        /** 64-bit difference hash over a 9x8 luma grid. */
        fun dHash(frame: LumaFrame): Long {
            var hash = 0L
            for (row in 0 until 8) {
                val y = ((row * 2 + 1) * frame.height) / 16
                var prev = frame.at(frame.width / 18, y)
                for (col in 1 until 9) {
                    val v = frame.at(((col * 2 + 1) * frame.width) / 18, y)
                    hash = (hash shl 1) or if (prev > v) 1L else 0L
                    prev = v
                }
            }
            return hash
        }

        fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
    }
}
