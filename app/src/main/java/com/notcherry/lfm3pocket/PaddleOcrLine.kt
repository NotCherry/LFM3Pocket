@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

/**
 * Pure model for one quality-OCR result line (PaddleOCR prep, spec
 * `spec-paddleocr-quality-preprocessor.md` slices 1-3).
 *
 * Coordinates are normalised to 0..1000 on both axes, the same space
 * [MirageBox] uses, so Mirage boxes and PaddleOCR polygons can be compared
 * without rescaling. Text is verbatim engine output: this layer never
 * silently corrects, translates, or invents characters. A low-confidence
 * line is marked `[?]` for display instead of being "fixed".
 */

/** One polygon vertex in 0..1000 normalised image coordinates. */
data class OcrPoint(val x: Int, val y: Int) {
    init {
        require(x in 0..1000 && y in 0..1000) { "OCR point outside 0..1000: ($x, $y)" }
    }
}

/** One recognised word inside a line, when the engine reports word splits. */
data class PaddleOcrWord(
    val text: String,
    val confidence: Double? = null,
) {
    init {
        require(text.isNotBlank()) { "OCR word text must not be blank" }
        require(confidence == null || (confidence.isFinite() && confidence in 0.0..1.0)) {
            "OCR word confidence outside 0..1: $confidence"
        }
    }
}

/**
 * One recognised text line. [polygon] is the detection polygon (DBNet-style,
 * usually 4 points); it may be empty when a source has no geometry, in which
 * case reading order falls back to input order for that line. [confidence]
 * is the recogniser score in 0..1, or null when the engine reports none.
 */
data class PaddleOcrLine(
    val id: Int,
    val text: String,
    val polygon: List<OcrPoint> = emptyList(),
    val confidence: Double? = null,
    val words: List<PaddleOcrWord> = emptyList(),
) {
    init {
        require(id >= 1) { "OCR line id must start at 1: $id" }
        require(polygon.isEmpty() || polygon.size >= 3) {
            "OCR polygon needs at least 3 points, got ${polygon.size}"
        }
        require(confidence == null || (confidence.isFinite() && confidence in 0.0..1.0)) {
            "OCR line confidence outside 0..1: $confidence"
        }
    }

    val left: Int? get() = polygon.minOfOrNull { it.x }
    val top: Int? get() = polygon.minOfOrNull { it.y }
    val right: Int? get() = polygon.maxOfOrNull { it.x }
    val bottom: Int? get() = polygon.maxOfOrNull { it.y }

    val width: Int get() = if (polygon.isEmpty()) 0 else (right ?: 0) - (left ?: 0)
    val height: Int get() = if (polygon.isEmpty()) 0 else (bottom ?: 0) - (top ?: 0)
    val centerX: Int? get() = if (polygon.isEmpty()) null else ((left ?: 0) + (right ?: 0)) / 2
    val centerY: Int? get() = if (polygon.isEmpty()) null else ((top ?: 0) + (bottom ?: 0)) / 2

    /** Axis-aligned bounds as a [MirageBox], or null without geometry. */
    fun bounds(): MirageBox? {
        if (polygon.isEmpty()) return null
        return MirageBox(left ?: 0, top ?: 0, right ?: 0, bottom ?: 0)
    }

    val isLowConfidence: Boolean
        get() = confidence != null && confidence < LOW_CONFIDENCE_THRESHOLD

    /** Verbatim text, with an honest `[?]` marker on low-confidence lines. */
    fun displayText(): String = if (isLowConfidence) "$text [?]" else text

    companion object {
        /** Below this recogniser score a line is shown as uncertain, never corrected. */
        const val LOW_CONFIDENCE_THRESHOLD = 0.60

        /**
         * Drops blank lines, trims outer whitespace only, and reassigns
         * sequential ids from 1 in input order (upstream ids are not trusted,
         * same rule as [MirageRecord]). Internal spacing and diacritics are
         * preserved exactly.
         */
        fun sanitize(lines: List<PaddleOcrLine>): List<PaddleOcrLine> =
            lines.mapNotNull { line ->
                val trimmed = line.text.trim()
                if (trimmed.isEmpty()) {
                    null
                } else {
                    line.copy(text = trimmed)
                }
            }.mapIndexed { index, line -> line.copy(id = index + 1) }

        /** Builds a line from an axis-aligned box, e.g. a Mirage ROI or a fixture. */
        fun fromBox(
            id: Int,
            text: String,
            box: MirageBox?,
            confidence: Double? = null,
        ): PaddleOcrLine {
            val polygon = if (box == null) {
                emptyList()
            } else {
                listOf(
                    OcrPoint(box.left.coerceIn(0, 1000), box.top.coerceIn(0, 1000)),
                    OcrPoint(box.right.coerceIn(0, 1000), box.top.coerceIn(0, 1000)),
                    OcrPoint(box.right.coerceIn(0, 1000), box.bottom.coerceIn(0, 1000)),
                    OcrPoint(box.left.coerceIn(0, 1000), box.bottom.coerceIn(0, 1000)),
                )
            }
            return PaddleOcrLine(id = id, text = text, polygon = polygon, confidence = confidence)
        }
    }
}

/** Content classes the quality-OCR route distinguishes (spec section 3). */
enum class PaddleOcrContentKind {
    DOCUMENT,
    HANDWRITING,
    SIGN_OR_POSTER,
    RECEIPT_OR_TABLE,
    SCREENSHOT,
    WHITEBOARD,
    SENSITIVE_ID,
    PAYMENT_CARD,
    ;

    /**
     * ID documents and payment cards are read only on explicit ask and are
     * never stored: no ledger entry, no note proposal (spec section 3).
     */
    val storageRefused: Boolean
        get() = this == SENSITIVE_ID || this == PAYMENT_CARD
}
