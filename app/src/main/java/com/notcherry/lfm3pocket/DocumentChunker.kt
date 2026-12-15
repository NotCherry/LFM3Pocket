package com.notcherry.lfm3pocket

/** Splits extracted document text into bounded prompt chunks. */
object DocumentChunker {
    const val DEFAULT_MAX_TOTAL_CHARS = 12_000
    private const val MIN_CHUNK_CHARS = 50

    /** Package-visible for JVM property tests (same normalization as [chunk]). */
    @JvmStatic
    fun normalizeDocumentText(text: String?, maxChunkChars: Int, maxTotalChars: Int): String {
        if (text == null) return ""
        var normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim { it <= ' ' }
        if (normalized.isNotEmpty()) {
            val chunkLimit = maxOf(MIN_CHUNK_CHARS, maxChunkChars)
            val totalLimit = maxOf(chunkLimit, maxTotalChars)
            if (normalized.length > totalLimit) {
                normalized = normalized.substring(0, safeTruncateIndex(normalized, totalLimit))
                    .trim { it <= ' ' }
            }
        }
        return normalized
    }

    @JvmStatic
    fun chunk(text: String?, maxChunkChars: Int, maxTotalChars: Int): List<String> {
        val normalized = normalizeDocumentText(text, maxChunkChars, maxTotalChars)
        if (normalized.isEmpty()) return emptyList()
        val chunkLimit = maxOf(MIN_CHUNK_CHARS, maxChunkChars)

        val chunks = ArrayList<String>()
        var index = 0
        while (index < normalized.length) {
            var end = minOf(normalized.length, index + chunkLimit)
            if (end < normalized.length) {
                val split = lastBreak(normalized, index, end)
                if (split > index + (chunkLimit / 2)) end = split
            }
            end = clampChunkEnd(normalized, index, end, chunkLimit)
            val piece = normalized.substring(index, end).trim { it <= ' ' }
            if (piece.isNotEmpty()) chunks.add(piece)
            index = end
            while (index < normalized.length && Character.isWhitespace(normalized[index])) index++
        }
        return chunks
    }

    private fun safeTruncateIndex(text: String, maxChars: Int): Int =
        when {
            maxChars <= 0 -> 0
            maxChars >= text.length -> text.length
            Character.isHighSurrogate(text[maxChars - 1]) -> maxChars - 1
            else -> maxChars
        }

    /** Keeps `end <= index + chunkLimit` and never splits a UTF-16 surrogate pair. */
    private fun clampChunkEnd(text: String, index: Int, end: Int, chunkLimit: Int): Int {
        var clamped = minOf(end, minOf(text.length, index + chunkLimit))
        if (clamped < text.length && clamped > index && Character.isLowSurrogate(text[clamped])) {
            clamped--
        }
        if (clamped <= index) clamped = minOf(text.length, index + 1)
        return clamped
    }

    private fun lastBreak(text: String, start: Int, end: Int): Int {
        val paragraph = text.lastIndexOf("\n\n", end)
        val line = text.lastIndexOf('\n', end)
        val space = text.lastIndexOf(' ', end)
        return when {
            paragraph >= start -> paragraph
            line >= start -> line
            space >= start -> space
            else -> end
        }
    }
}
