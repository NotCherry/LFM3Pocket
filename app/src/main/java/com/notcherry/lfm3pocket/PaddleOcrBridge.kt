@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

import java.nio.ByteBuffer

/**
 * Bridge seam for the optional PaddleOCR quality engine (spec slices 2-3).
 *
 * Prep state: only the stub exists. There is no native runtime, no model
 * pack, and no download until the runtime spike (ADR 0072 draft) picks
 * ONNX Runtime Mobile, NCNN, or Paddle Lite and a real pack is pinned in
 * [PaddleOcrModelManifest]. Callers code against this interface and the
 * typed unavailable result, so the real bridge drops in without touching
 * the pipeline logic. A real implementation must serialise on the single
 * model lane shared with Mirage/Omni, be cancellable, and never run per
 * camera frame (spec sections 1 and 4.6).
 */
enum class PaddleOcrUnavailableReason {
    PIN_REQUIRED,
    RUNTIME_UNAVAILABLE,
    PACK_MISSING,
}

/** Availability of the quality-OCR bridge for a pack directory. */
data class PaddleOcrAvailability(
    val available: Boolean,
    val reason: PaddleOcrUnavailableReason?,
    val message: String,
) {
    companion object {
        fun ready(): PaddleOcrAvailability =
            PaddleOcrAvailability(available = true, reason = null, message = "")

        fun unavailable(
            reason: PaddleOcrUnavailableReason,
            message: String,
        ): PaddleOcrAvailability =
            PaddleOcrAvailability(available = false, reason = reason, message = message)
    }
}

/**
 * One recognition request over a captured still or ROI crop. [roi] is in
 * 0..1000 normalised coordinates; null means the whole image.
 */
data class PaddleOcrRequest(
    val imageWidth: Int,
    val imageHeight: Int,
    val languageTag: String = "pl",
    val roi: MirageBox? = null,
    val contentKind: PaddleOcrContentKind = PaddleOcrContentKind.DOCUMENT,
) {
    /** Validation problem, or null when the request is well-formed. */
    fun problem(packedRgbBytes: Int): String? {
        if (imageWidth <= 0 || imageHeight <= 0) return "image dimensions must be positive"
        val expected = imageWidth.toLong() * imageHeight.toLong() * 3L
        if (expected > Int.MAX_VALUE || packedRgbBytes.toLong() != expected) {
            return "rgb must hold width x height x 3 bytes"
        }
        if (languageTag.isBlank()) return "language tag is required"
        val box = roi ?: return null
        val inside = box.left in 0..1000 && box.right in 0..1000 &&
            box.top in 0..1000 && box.bottom in 0..1000 &&
            box.left < box.right && box.top < box.bottom
        return if (inside) null else "roi must be a non-empty box inside 0..1000"
    }
}

/** Typed outcome of a recognition call; callers never parse nulls. */
sealed class PaddleOcrResult {
    data class Success(
        /** Lines in reading order, ids sequential from 1. */
        val lines: List<PaddleOcrLine>,
        val engine: String,
        val modelPin: String,
    ) : PaddleOcrResult()

    data class Unavailable(
        val reason: PaddleOcrUnavailableReason,
        val message: String,
    ) : PaddleOcrResult()

    data class Error(val message: String) : PaddleOcrResult()
}

interface PaddleOcrBridge {
    fun availability(packDirPath: String?): PaddleOcrAvailability

    /** [packedRgb] holds width x height x 3 bytes, like the Mirage bridge. */
    fun recognize(request: PaddleOcrRequest, packedRgb: ByteBuffer): PaddleOcrResult
}

/**
 * The only bridge in the prep slice: always unavailable, with the honest
 * reason. Pin-required wins over runtime-unavailable because no runtime
 * choice can make an unpinned pack downloadable or loadable.
 */
object StubPaddleOcrBridge : PaddleOcrBridge {
    override fun availability(packDirPath: String?): PaddleOcrAvailability =
        if (PaddleOcrModelManifest.isPinned) {
            PaddleOcrAvailability.unavailable(
                PaddleOcrUnavailableReason.RUNTIME_UNAVAILABLE,
                "PaddleOCR runtime is not available in this build",
            )
        } else {
            PaddleOcrAvailability.unavailable(
                PaddleOcrUnavailableReason.PIN_REQUIRED,
                "PaddleOCR model pack is not pinned yet",
            )
        }

    override fun recognize(
        request: PaddleOcrRequest,
        packedRgb: ByteBuffer,
    ): PaddleOcrResult {
        val problem = request.problem(packedRgb.remaining())
        if (problem != null) return PaddleOcrResult.Error(problem)
        val availability = availability(null)
        return PaddleOcrResult.Unavailable(
            reason = availability.reason ?: PaddleOcrUnavailableReason.RUNTIME_UNAVAILABLE,
            message = availability.message,
        )
    }
}
