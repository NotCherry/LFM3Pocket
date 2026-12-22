package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * PDF coverage report (spec §1): how many pages had an extractable text
 * layer and which pages were skipped as scans, so a summary never looks
 * complete when the middle of the document was silently unread.
 * [known] is false when page structure cannot be parsed (object
 * streams, encryption); callers must say coverage is unknown rather
 * than invent numbers.
 */
data class PdfCoverage(
    val totalPages: Int,
    val pagesWithText: List<Int>,
    val skippedPages: List<Int>,
    val known: Boolean,
) {
    val readPages: Int get() = pagesWithText.size

    /** English prompt line so the model reports coverage too. */
    fun promptLine(): String =
        if (!known) {
            "[PDF coverage: page count unknown; some pages may be scans without a text layer]"
        } else if (skippedPages.isEmpty()) {
            "[PDF coverage: read text from all $totalPages page(s)]"
        } else {
            "[PDF coverage: read text from $readPages of $totalPages pages; " +
                "skipped page(s) ${skippedPages.joinToString(", ")} " +
                "(no text layer, likely scans)]"
        }
}

/**
 * Page-level coverage from uncompressed page dictionaries: follow
 * Catalog → Pages → Kids for true page order, map each page's
 * /Contents streams, and classify a page as read only when a content
 * stream actually carries text operators. Bounded like the extractor.
 */
object PdfCoverageAnalyzer {
    private const val MAX_INFLATED_BYTES = 2 * 1024 * 1024
    private const val INFLATE_CHUNK_BYTES = 16 * 1024
    private val OBJECT = Regex("""(\d+)\s+\d+\s+obj\b(.*?)\bendobj""", RegexOption.DOT_MATCHES_ALL)
    private val PAGE_TYPE = Regex("""/Type\s*/Page(?![A-Za-z])""")
    private val PAGES_TYPE = Regex("""/Type\s*/Pages(?![A-Za-z])""")
    private val CATALOG_PAGES = Regex("""/Pages\s+(\d+)\s+\d+\s+R""")
    private val KIDS = Regex("""/Kids\s*\[([^\]]*)]""")
    private val CONTENTS_REF = Regex("""/Contents\s+(\d+)\s+\d+\s+R""")
    private val CONTENTS_ARRAY = Regex("""/Contents\s*\[([^\]]*)]""")
    private val REF = Regex("""(\d+)\s+\d+\s+R""")

    private class PdfObject(val dict: String, val stream: ByteArray?)

    fun analyze(file: File?, cancelled: AtomicBoolean? = null): PdfCoverage {
        val len = file?.length() ?: 0L
        return if (file == null || !file.isFile || len !in 16..DocumentAttachmentReader.MAX_PDF_BYTES) {
            PdfCoverage(0, emptyList(), emptyList(), false)
        } else {
            analyze(file.readBytes(), cancelled)
        }
    }

    fun analyze(data: ByteArray, cancelled: AtomicBoolean? = null): PdfCoverage {
        val objects = parseObjects(data, String(data, StandardCharsets.ISO_8859_1), cancelled)
        val pageIds = if (cancelled?.get() == true) emptyList() else orderedPageIds(objects)
        val withText = ArrayList<Int>()
        val skipped = ArrayList<Int>()
        for ((index, pageId) in pageIds.withIndex()) {
            if (cancelled?.get() == true) break
            val page = objects[pageId]
            val hasText = page != null && contentRefs(page.dict).any { ref ->
                objects[ref]?.let { streamHasText(it) } == true
            }
            if (hasText) withText.add(index + 1) else skipped.add(index + 1)
        }
        return if (cancelled?.get() == true || pageIds.isEmpty()) {
            PdfCoverage(0, emptyList(), emptyList(), false)
        } else {
            PdfCoverage(pageIds.size, withText, skipped, true)
        }
    }

    private fun parseObjects(
        data: ByteArray,
        latin: String,
        cancelled: AtomicBoolean?,
    ): HashMap<Int, PdfObject> {
        val objects = HashMap<Int, PdfObject>()
        if (cancelled?.get() == true) return objects
        if (data.size >= 16 && latin.startsWith("%PDF-") && !latin.contains("/Encrypt")) {
            for (match in OBJECT.findAll(latin)) {
                if (cancelled?.get() == true) break
                match.groupValues[1].toIntOrNull()?.let { id ->
                    objects[id] = parseObject(match.groupValues[2])
                }
            }
        }
        return objects
    }

    private fun parseObject(body: String): PdfObject {
        val streamAt = body.indexOf("stream")
        var result = PdfObject(body, null)
        if (streamAt >= 0) {
            val dict = body.substring(0, streamAt)
            if (isImageDict(dict)) return PdfObject(dict, null)
            var start = streamAt + "stream".length
            if (start < body.length && body[start] == '\r') start++
            if (start < body.length && body[start] == '\n') start++
            val end = body.lastIndexOf("endstream")
            result = if (end <= start) {
                PdfObject(dict, null)
            } else {
                // Re-slice raw bytes: the latin view is byte-preserving (ISO-8859-1).
                val raw = body.substring(start, end).trimEnd('\r', '\n')
                PdfObject(dict, raw.toByteArray(StandardCharsets.ISO_8859_1))
            }
        }
        return result
    }

    private fun orderedPageIds(objects: Map<Int, PdfObject>): List<Int> {
        val catalog = objects.values.firstOrNull { it.dict.contains("/Type") && it.dict.contains("/Catalog") }
        val rootRef = catalog?.let { CATALOG_PAGES.find(it.dict)?.groupValues?.get(1)?.toIntOrNull() }
        val ordered = ArrayList<Int>()
        if (rootRef != null) collectPages(rootRef, objects, ordered, HashSet())
        if (ordered.isNotEmpty()) return ordered
        return objects.entries
            .filter { PAGE_TYPE.containsMatchIn(it.value.dict) }
            .map { it.key }
            .sorted()
    }

    private fun collectPages(
        id: Int,
        objects: Map<Int, PdfObject>,
        out: MutableList<Int>,
        seen: MutableSet<Int>,
    ) {
        if (!seen.add(id)) return
        val obj = objects[id] ?: return
        when {
            PAGE_TYPE.containsMatchIn(obj.dict) -> out.add(id)
            PAGES_TYPE.containsMatchIn(obj.dict) || KIDS.containsMatchIn(obj.dict) -> {
                val kids = KIDS.find(obj.dict)?.groupValues?.get(1).orEmpty()
                REF.findAll(kids).forEach { ref ->
                    ref.groupValues[1].toIntOrNull()?.let { collectPages(it, objects, out, seen) }
                }
            }
        }
    }

    private fun contentRefs(dict: String): List<Int> {
        CONTENTS_REF.find(dict)?.let {
            return listOfNotNull(it.groupValues[1].toIntOrNull())
        }
        val array = CONTENTS_ARRAY.find(dict)?.groupValues?.get(1).orEmpty()
        return REF.findAll(array).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
    }

    private fun streamHasText(obj: PdfObject): Boolean {
        if (isImageDict(obj.dict)) return false
        val decoded = obj.stream?.let { stream ->
            if (obj.dict.contains("/FlateDecode")) inflate(stream) else stream
        }
        val text = decoded?.let { String(it, StandardCharsets.ISO_8859_1) }.orEmpty()
        return text.contains("BT") &&
            (text.contains(" Tj") || text.contains(" TJ") || text.contains(" '") || text.contains(" \""))
    }

    private fun inflate(data: ByteArray): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            drainInflater(inflater, MAX_INFLATED_BYTES, INFLATE_CHUNK_BYTES)
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }
}

private fun isImageDict(dict: String): Boolean =
    dict.contains("/Subtype /Image") || dict.contains("/Subtype/Image") ||
        dict.contains("/DCTDecode") || dict.contains("/JPXDecode") ||
        dict.contains("/CCITTFaxDecode")

private fun drainInflater(inflater: Inflater, maxBytes: Int, chunkBytes: Int): ByteArray? {
    val buffer = ByteArray(chunkBytes)
    val out = ByteArrayOutputStream()
    while (!inflater.finished() && out.size() < maxBytes) {
        val count = inflater.inflate(buffer, 0, minOf(buffer.size, maxBytes - out.size()))
        if (count > 0) {
            out.write(buffer, 0, count)
        } else if (inflater.needsInput() || inflater.needsDictionary()) {
            break
        }
    }
    return if (out.size() == 0) null else out.toByteArray()
}
