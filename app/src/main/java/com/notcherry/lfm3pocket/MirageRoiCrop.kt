@file:Suppress(
    "ReturnCount", "CyclomaticComplexMethod", "TooManyFunctions",
    "LoopWithTooManyJumpStatements", "LongParameterList",
    "TooGenericExceptionCaught", "SwallowedException",
)
package com.notcherry.lfm3pocket

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Axis-aligned pixel rectangle, right/bottom exclusive, inside a frame.
 * Produced by [MirageRoi]; consumed by the detail-crop path (issue #583 PR4).
 */
data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    init {
        require(left >= 0 && top >= 0 && right > left && bottom > top) {
            "empty or negative PixelRect"
        }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top

    /** Stable `left,top,right,bottom` form for intent extras / logs. */
    fun encode(): String = "$left,$top,$right,$bottom"

    companion object {
        fun decode(raw: String?): PixelRect? {
            val fields = raw?.split(",") ?: return null
            if (fields.size != 4) return null
            val parts = fields.mapNotNull { it.trim().toIntOrNull() }
            if (parts.size != 4) return null
            return try {
                PixelRect(parts[0], parts[1], parts[2], parts[3])
            } catch (invalid: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * ROI crop geometry from Mirage boxes (issue #583 PR4, detail/note flow).
 *
 * Mirage emits 0..1000 normalised boxes; code — never the model — turns them
 * into the crop fed to Omni detail vision: union of the relevant boxes,
 * proportional padding so ascenders/descenders and box jitter survive, then
 * clamp to the frame. Axis-aligned only: perspective dewarp of an angled
 * page is deliberately out of scope until device eval shows it is needed
 * (a warped crop of a misread quad is worse than an honest rectangle).
 * Pure logic, no Android types, unit-tested.
 */
object MirageRoi {
    /** Padding per side as a fraction of box size. */
    const val DEFAULT_PADDING_FRACTION = 0.08

    /** Floor padding in normalised units, so tiny sign boxes still breathe. */
    const val MIN_PADDING_PERMILLE = 12

    /** Object names that mark a readable surface when no text box exists. */
    private val DOCUMENT_HINTS = listOf(
        "document", "paper", "note", "poster", "sign", "page", "book",
        "letter", "receipt", "label", "board", "screen", "kartka",
        "notatka", "plakat", "znak", "dokument", "ksiazka", "książka",
    )

    /** Sanitised box (swapped corners fixed, clamped 0..1000), or null if degenerate. */
    fun sanitize(box: MirageBox): MirageBox? {
        val left = minOf(box.left, box.right).coerceIn(0, 1000)
        val right = maxOf(box.left, box.right).coerceIn(0, 1000)
        val top = minOf(box.top, box.bottom).coerceIn(0, 1000)
        val bottom = maxOf(box.top, box.bottom).coerceIn(0, 1000)
        if (right <= left || bottom <= top) return null
        return MirageBox(left, top, right, bottom)
    }

    /** Smallest box covering every non-degenerate input, or null if none. */
    fun union(boxes: List<MirageBox>): MirageBox? {
        val clean = boxes.mapNotNull { sanitize(it) }
        if (clean.isEmpty()) return null
        return MirageBox(
            left = clean.minOf { it.left },
            top = clean.minOf { it.top },
            right = clean.maxOf { it.right },
            bottom = clean.maxOf { it.bottom },
        )
    }

    /**
     * Box grown by [fraction] of its own size per side (at least
     * [MIN_PADDING_PERMILLE] normalised units), clamped to 0..1000.
     * Returns null for a degenerate box or a negative/NaN fraction.
     */
    fun padded(
        box: MirageBox,
        fraction: Double = DEFAULT_PADDING_FRACTION,
    ): MirageBox? {
        if (!fraction.isFinite() || fraction < 0.0) return null
        val clean = sanitize(box) ?: return null
        val padX = maxOf(
            ((clean.right - clean.left) * fraction).roundToInt(),
            MIN_PADDING_PERMILLE,
        )
        val padY = maxOf(
            ((clean.bottom - clean.top) * fraction).roundToInt(),
            MIN_PADDING_PERMILLE,
        )
        return MirageBox(
            left = (clean.left - padX).coerceIn(0, 1000),
            top = (clean.top - padY).coerceIn(0, 1000),
            right = (clean.right + padX).coerceIn(0, 1000),
            bottom = (clean.bottom + padY).coerceIn(0, 1000),
        )
    }

    /**
     * Normalised box -> pixel rect in a [frameWidth]x[frameHeight] frame.
     * Left/top floor, right/bottom ceil, so the crop never shaves a pixel
     * the box claimed; result clamped inside the frame, at least 1x1.
     */
    fun toPixelRect(box: MirageBox, frameWidth: Int, frameHeight: Int): PixelRect? {
        if (frameWidth <= 0 || frameHeight <= 0) return null
        val clean = sanitize(box) ?: return null
        val left = floor(clean.left * frameWidth / 1000.0).toInt()
            .coerceIn(0, frameWidth - 1)
        val top = floor(clean.top * frameHeight / 1000.0).toInt()
            .coerceIn(0, frameHeight - 1)
        val right = ceil(clean.right * frameWidth / 1000.0).toInt()
            .coerceIn(left + 1, frameWidth)
        val bottom = ceil(clean.bottom * frameHeight / 1000.0).toInt()
            .coerceIn(top + 1, frameHeight)
        return PixelRect(left, top, right, bottom)
    }

    /**
     * Grows [rect] around its centre to at least [minWidth]x[minHeight]
     * (detail vision starves on a 40px sliver), shifting back inside the
     * frame instead of shrinking when the centre is near an edge. A frame
     * smaller than the minimum simply yields the whole frame on that axis.
     */
    fun ensureMinSize(
        rect: PixelRect,
        frameWidth: Int,
        frameHeight: Int,
        minWidth: Int,
        minHeight: Int,
    ): PixelRect {
        if (frameWidth <= 0 || frameHeight <= 0) return rect
        val width = minOf(maxOf(rect.width, minWidth), frameWidth)
        val height = minOf(maxOf(rect.height, minHeight), frameHeight)
        val left = (rect.left + rect.width / 2 - width / 2)
            .coerceIn(0, frameWidth - width)
        val top = (rect.top + rect.height / 2 - height / 2)
            .coerceIn(0, frameHeight - height)
        return PixelRect(left, top, left + width, top + height)
    }

    /**
     * Detail ROI for a record: union of OCR text boxes first (the note/sign
     * itself), else the largest document-like object box, else null — the
     * caller then falls back to the full frame instead of inventing a crop.
     */
    fun detailBox(record: MirageRecord): MirageBox? {
        union(record.text.mapNotNull { it.bbox })?.let { return it }
        val documents = record.objects.filter { obj ->
            obj.bbox != null && DOCUMENT_HINTS.any { hint ->
                obj.name.lowercase().contains(hint)
            }
        }
        return documents.mapNotNull { it.bbox }
            .mapNotNull { sanitize(it) }
            .maxByOrNull { (it.right - it.left).toLong() * (it.bottom - it.top) }
    }

    /** Full pipeline: record -> padded, clamped pixel ROI, or null. */
    @Suppress("LongParameterList") // Frame + padding + minimum mirror the geometry.
    fun detailRoi(
        record: MirageRecord,
        frameWidth: Int,
        frameHeight: Int,
        paddingFraction: Double = DEFAULT_PADDING_FRACTION,
        minWidth: Int = 0,
        minHeight: Int = 0,
    ): PixelRect? {
        val box = detailBox(record)?.let { padded(it, paddingFraction) } ?: return null
        val rect = toPixelRect(box, frameWidth, frameHeight) ?: return null
        return ensureMinSize(rect, frameWidth, frameHeight, minWidth, minHeight)
    }

    /** Crops packed RGB to [rect]; rect must lie inside [frame]. */
    fun crop(frame: RgbFrame, rect: PixelRect): RgbFrame {
        require(rect.right <= frame.width && rect.bottom <= frame.height) {
            "crop rect outside frame"
        }
        val out = ByteArray(rect.width * rect.height * 3)
        val rowBytes = rect.width * 3
        for (row in 0 until rect.height) {
            val src = ((rect.top + row) * frame.width + rect.left) * 3
            System.arraycopy(frame.packedRgb, src, out, row * rowBytes, rowBytes)
        }
        return RgbFrame(rect.width, rect.height, out)
    }
}
