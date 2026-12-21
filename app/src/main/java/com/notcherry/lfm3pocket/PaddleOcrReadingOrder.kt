@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

/**
 * Deterministic reading order for quality-OCR lines (spec section 4.3):
 * column clustering by x-interval overlap, then top-to-bottom inside each
 * column, columns left to right.
 *
 * A line spanning most of the page width (a title or footer over two
 * columns) is a block separator: lines above it are ordered first, then the
 * spanning line, then the rest. Without that rule a full-width title would
 * merge both columns into one cluster and interleave them row by row.
 *
 * Lines without geometry cannot be clustered; they keep their relative
 * input order after all positioned lines. Receipts keep item and price
 * columns separate here on purpose: [columns] exposes the clusters so a
 * later flow can pair rows by y instead of guessing from flattened text.
 */
object PaddleOcrReadingOrder {
    /** Width (0..1000 space) at or above which a line separates column blocks. */
    const val SPANNING_WIDTH = 700

    /** Minimum x-overlap, as a share of the narrower line, to join a column. */
    const val COLUMN_OVERLAP_RATIO = 0.35

    /** Left edges this close (0..1000 space) join a column even without overlap. */
    const val COLUMN_LEFT_TOLERANCE = 40

    /** Lines in reading order, ids reassigned sequentially from 1. */
    fun order(lines: List<PaddleOcrLine>): List<PaddleOcrLine> {
        val clean = PaddleOcrLine.sanitize(lines)
        val positioned = clean.filter { it.polygon.isNotEmpty() }
        val unpositioned = clean.filter { it.polygon.isEmpty() }
        val ordered = orderBlock(positioned) + unpositioned
        return ordered.mapIndexed { index, line -> line.copy(id = index + 1) }
    }

    /**
     * Column clusters of the positioned lines, left to right, each sorted
     * top to bottom. Spanning lines form their own single-line cluster in
     * vertical position relative to the blocks they separate is not kept
     * here; use [order] for the flattened sequence.
     */
    fun columns(lines: List<PaddleOcrLine>): List<List<PaddleOcrLine>> {
        val positioned = PaddleOcrLine.sanitize(lines).filter { it.polygon.isNotEmpty() }
        val spanning = positioned.filter { it.width >= SPANNING_WIDTH }
        val rest = positioned.filter { it.width < SPANNING_WIDTH }
        val clusters = cluster(rest).map { sortColumn(it) }
        return clusters + spanning.sortedBy { it.top ?: 0 }.map { listOf(it) }
    }

    /**
     * Merges same-row fragments inside one column when the horizontal gap
     * is at most [maxGap] (0..1000 space): a line the detector split in two
     * becomes one line again. Merged confidence is the minimum of the parts
     * (conservative: the weakest fragment bounds trust in the whole), and
     * the polygon becomes the axis-aligned union. Fragments on different
     * rows or in different columns are never merged.
     */
    fun mergeRowFragments(
        lines: List<PaddleOcrLine>,
        maxGap: Int = 30,
    ): List<PaddleOcrLine> {
        val ordered = order(lines)
        val merged = ArrayList<PaddleOcrLine>()
        for (line in ordered) {
            val previous = merged.lastOrNull()
            if (previous != null && canMerge(previous, line, maxGap)) {
                merged[merged.lastIndex] = mergePair(previous, line)
            } else {
                merged.add(line)
            }
        }
        return merged.mapIndexed { index, line -> line.copy(id = index + 1) }
    }

    private fun orderBlock(positioned: List<PaddleOcrLine>): List<PaddleOcrLine> {
        if (positioned.isEmpty()) return emptyList()
        val byTop = positioned.sortedWith(
            compareBy<PaddleOcrLine> { it.top ?: 0 }.thenBy { it.left ?: 0 },
        )
        val out = ArrayList<PaddleOcrLine>()
        var segment = ArrayList<PaddleOcrLine>()
        for (line in byTop) {
            if (line.width >= SPANNING_WIDTH && segment.isNotEmpty()) {
                out.addAll(orderSegment(segment))
                segment = ArrayList()
                out.add(line)
            } else if (line.width >= SPANNING_WIDTH) {
                out.add(line)
            } else {
                segment.add(line)
            }
        }
        out.addAll(orderSegment(segment))
        return out
    }

    private fun orderSegment(segment: List<PaddleOcrLine>): List<PaddleOcrLine> =
        cluster(segment)
            .sortedBy { column -> column.minOf { it.left ?: 0 } }
            .flatMap { sortColumn(it) }

    /** Greedy x-overlap clustering; input order is left edge, then top. */
    private fun cluster(lines: List<PaddleOcrLine>): List<List<PaddleOcrLine>> {
        val sorted = lines.sortedWith(
            compareBy<PaddleOcrLine> { it.left ?: 0 }.thenBy { it.top ?: 0 },
        )
        val columns = ArrayList<ArrayList<PaddleOcrLine>>()
        for (line in sorted) {
            val target = columns.firstOrNull { column ->
                column.any { member -> sameColumn(member, line) }
            }
            if (target == null) {
                columns.add(arrayListOf(line))
            } else {
                target.add(line)
            }
        }
        return columns
    }

    private fun sameColumn(a: PaddleOcrLine, b: PaddleOcrLine): Boolean {
        val overlap = minOf(a.right ?: 0, b.right ?: 0) - maxOf(a.left ?: 0, b.left ?: 0)
        val narrower = minOf(a.width, b.width).coerceAtLeast(1)
        if (overlap.toDouble() / narrower >= COLUMN_OVERLAP_RATIO) return true
        val leftDelta = kotlin.math.abs((a.left ?: 0) - (b.left ?: 0))
        return leftDelta <= COLUMN_LEFT_TOLERANCE
    }

    /** Top to bottom; lines sharing a row band go left to right. */
    private fun sortColumn(column: List<PaddleOcrLine>): List<PaddleOcrLine> {
        val byTop = column.sortedWith(
            compareBy<PaddleOcrLine> { it.top ?: 0 }.thenBy { it.left ?: 0 },
        )
        val out = ArrayList<PaddleOcrLine>()
        var row = ArrayList<PaddleOcrLine>()
        var rowTop = Int.MIN_VALUE
        for (line in byTop) {
            val top = line.top ?: 0
            val tolerance = maxOf(8, line.height / 2)
            if (row.isNotEmpty() && top - rowTop > tolerance) {
                out.addAll(row.sortedBy { it.left ?: 0 })
                row = ArrayList()
            }
            if (row.isEmpty()) rowTop = top
            row.add(line)
        }
        out.addAll(row.sortedBy { it.left ?: 0 })
        return out
    }

    private fun canMerge(a: PaddleOcrLine, b: PaddleOcrLine, maxGap: Int): Boolean {
        if (a.polygon.isEmpty() || b.polygon.isEmpty()) return false
        val verticalOverlap = minOf(a.bottom ?: 0, b.bottom ?: 0) -
            maxOf(a.top ?: 0, b.top ?: 0)
        if (verticalOverlap <= 0) return false
        val gap = (b.left ?: 0) - (a.right ?: 0)
        return gap in 0..maxGap
    }

    private fun mergePair(a: PaddleOcrLine, b: PaddleOcrLine): PaddleOcrLine {
        val left = minOf(a.left ?: 0, b.left ?: 0)
        val top = minOf(a.top ?: 0, b.top ?: 0)
        val right = maxOf(a.right ?: 0, b.right ?: 0)
        val bottom = maxOf(a.bottom ?: 0, b.bottom ?: 0)
        val confidence = listOfNotNull(a.confidence, b.confidence).minOrNull()
        return PaddleOcrLine(
            id = a.id,
            text = a.text + " " + b.text,
            polygon = listOf(
                OcrPoint(left, top),
                OcrPoint(right, top),
                OcrPoint(right, bottom),
                OcrPoint(left, bottom),
            ),
            confidence = confidence,
            words = a.words + b.words,
        )
    }
}
