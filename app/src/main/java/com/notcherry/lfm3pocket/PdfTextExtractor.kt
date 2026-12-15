package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.HashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Lightweight pure-Java offline PDF text extractor (zero external dependencies, F-Droid friendly).
 * Supports uncompressed and `/FlateDecode` content streams, literal strings `(...)`,
 * hex strings `<...>`, `Tj`/`TJ`/`'`/`"` text operators, and basic
 * `/ToUnicode` CMap tables with strict memory caps against zip bombs.
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves Java surface.
object PdfTextExtractor {
    private const val MAX_STREAM_INFLATED_BYTES = 2 * 1024 * 1024
    private const val MAX_TOTAL_INFLATED_BYTES = 8 * 1024 * 1024
    private const val MAX_STREAMS = 512

    /**
     * Extracts up to [maxChars] of readable text from a PDF file.
     * Returns empty if encrypted, image-only (scanned), or without text streams.
     */
    @Throws(IOException::class)
    @JvmStatic
    fun extract(file: File?, maxChars: Int): String = extract(file, maxChars, null)

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    @Throws(IOException::class)
    @JvmStatic
    fun extract(file: File?, maxChars: Int, cancelled: AtomicBoolean?): String {
        if (file == null || !file.isFile || maxChars <= 0) return ""
        if (cancelled != null && cancelled.get()) return ""
        val len = file.length()
        if (len < 16 || len > DocumentAttachmentReader.MAX_PDF_BYTES) return ""
        val data = readAllBytes(file, len.toInt())
        return extract(data, maxChars, cancelled)
    }

    @JvmStatic
    fun extract(data: ByteArray?, maxChars: Int): String = extract(data, maxChars, null)

    @Suppress("ComplexCondition", "CyclomaticComplexMethod", "LongMethod",
        "LoopWithTooManyJumpStatements", "NestedBlockDepth", "ReturnCount")
    // Mechanical conversion; preserves Java guards, loop and nesting.
    @JvmStatic
    fun extract(data: ByteArray?, maxChars: Int, cancelled: AtomicBoolean?): String {
        if (data == null || data.size < 16 || maxChars <= 0) return ""
        if (cancelled != null && cancelled.get()) return ""
        val latin = String(data, StandardCharsets.ISO_8859_1)
        if (!latin.startsWith("%PDF-")) return ""
        if (latin.contains("/Encrypt ") || latin.contains("/Encrypt\n") ||
            latin.contains("/Encrypt\r") || latin.contains("/Encrypt<")
        ) {
            return ""
        }
        val toUnicode = HashMap<Int, String>()
        val extracted = StringBuilder(minOf(maxChars, 4096))
        var totalInflated = 0
        var streamCount = 0
        // First pass: collect ToUnicode CMaps and content streams (decoded streams are
        // stored only up to our memory budget, in case CMaps appear after content).
        val contentStreams = ArrayList<String>()
        var cursor = 0
        while (cursor < data.size && streamCount < MAX_STREAMS &&
            totalInflated < MAX_TOTAL_INFLATED_BYTES
        ) {
            if (cancelled != null && cancelled.get()) return ""
            val streamIdx = indexOfToken(latin, "stream", cursor)
            if (streamIdx < 0) break
            val dictStart = maxOf(0, latin.lastIndexOf("<<", streamIdx))
            val dict = latin.substring(dictStart, streamIdx)
            var bodyStart = streamIdx + 6
            if (bodyStart < data.size && data[bodyStart].toInt() == '\r'.code) bodyStart++
            if (bodyStart < data.size && data[bodyStart].toInt() == '\n'.code) bodyStart++
            val endIdx = latin.indexOf("endstream", bodyStart)
            if (endIdx < 0) break
            var bodyEnd = endIdx
            while (bodyEnd > bodyStart &&
                (data[bodyEnd - 1].toInt() == '\n'.code || data[bodyEnd - 1].toInt() == '\r'.code)
            ) {
                bodyEnd--
            }
            cursor = maxOf(cursor + 1, endIdx + 9)
            streamCount++
            val isFlate = dict.contains("/FlateDecode")
            if (dict.contains("/DCTDecode") || dict.contains("/JPXDecode") ||
                dict.contains("/CCITTFaxDecode") || dict.contains("/Subtype /Image") ||
                dict.contains("/Subtype/Image")
            ) {
                continue
            }
            val decoded: ByteArray
            if (isFlate) {
                val remaining =
                    minOf(MAX_STREAM_INFLATED_BYTES, MAX_TOTAL_INFLATED_BYTES - totalInflated)
                val inflated =
                    inflateBounded(data, bodyStart, bodyEnd - bodyStart, remaining, cancelled)
                if (inflated == null) continue
                decoded = inflated
                totalInflated += decoded.size
            } else {
                val rawLen = bodyEnd - bodyStart
                if (rawLen <= 0 || rawLen > MAX_STREAM_INFLATED_BYTES) continue
                decoded = ByteArray(rawLen)
                System.arraycopy(data, bodyStart, decoded, 0, rawLen)
                totalInflated += rawLen
            }
            val streamText = String(decoded, StandardCharsets.ISO_8859_1)
            if (streamText.contains("begincmap") || streamText.contains("beginbfchar") ||
                streamText.contains("beginbfrange")
            ) {
                parseCMap(streamText, toUnicode)
            } else if (streamText.contains("BT") && streamText.contains("ET")) {
                contentStreams.add(streamText)
            }
        }
        for (content in contentStreams) {
            if (extracted.length >= maxChars) break
            if (cancelled != null && cancelled.get()) return ""
            extractTextOperators(content, toUnicode, extracted, maxChars, cancelled)
            if (extracted.length > 0 && extracted[extracted.length - 1] != '\n') {
                extracted.append('\n')
            }
        }
        return normalizeWhitespace(extracted.toString(), maxChars)
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "LoopWithTooManyJumpStatements",
        "NestedBlockDepth") // Mechanical conversion; preserves Java parsing loops.
    private fun parseCMap(cmap: String, map: MutableMap<Int, String>) {
        var pos = 0
        while (pos < cmap.length) {
            val bfchar = cmap.indexOf("beginbfchar", pos)
            if (bfchar < 0) break
            val end = cmap.indexOf("endbfchar", bfchar)
            if (end < 0) break
            val block = cmap.substring(bfchar + 11, end)
            var i = 0
            while (i < block.length) {
                val aStart = block.indexOf('<', i)
                if (aStart < 0) break
                val aEnd = block.indexOf('>', aStart + 1)
                if (aEnd < 0) break
                val bStart = block.indexOf('<', aEnd + 1)
                if (bStart < 0) break
                val bEnd = block.indexOf('>', bStart + 1)
                if (bEnd < 0) break
                i = bEnd + 1
                val src = parseHexInt(block.substring(aStart + 1, aEnd))
                val dst = decodeUnicodeHex(block.substring(bStart + 1, bEnd))
                if (src != null && dst.isNotEmpty() && map.size < 4096) {
                    map[src] = dst
                }
            }
            pos = end + 9
        }
        pos = 0
        while (pos < cmap.length) {
            val bfrange = cmap.indexOf("beginbfrange", pos)
            if (bfrange < 0) break
            val end = cmap.indexOf("endbfrange", bfrange)
            if (end < 0) break
            val block = cmap.substring(bfrange + 12, end)
            var i = 0
            while (i < block.length) {
                val aStart = block.indexOf('<', i)
                if (aStart < 0) break
                val aEnd = block.indexOf('>', aStart + 1)
                if (aEnd < 0) break
                val bStart = block.indexOf('<', aEnd + 1)
                if (bStart < 0) break
                val bEnd = block.indexOf('>', bStart + 1)
                if (bEnd < 0) break
                val cStart = block.indexOf('<', bEnd + 1)
                if (cStart < 0) break
                val cEnd = block.indexOf('>', cStart + 1)
                if (cEnd < 0) break
                i = cEnd + 1
                val lo = parseHexInt(block.substring(aStart + 1, aEnd))
                val hi = parseHexInt(block.substring(bStart + 1, bEnd))
                val dstStart = parseHexInt(block.substring(cStart + 1, cEnd))
                if (lo != null && hi != null && dstStart != null && hi >= lo && hi - lo <= 256) {
                    for (code in lo..hi) {
                        if (map.size >= 4096) break
                        val cp = dstStart + (code - lo)
                        if (Character.isValidCodePoint(cp)) {
                            map[code] = String(Character.toChars(cp))
                        }
                    }
                }
            }
            pos = end + 10
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "LoopWithTooManyJumpStatements",
        "NestedBlockDepth") // Mechanical conversion; preserves Java operator parsing.
    private fun extractTextOperators(stream: String, toUnicode: MutableMap<Int, String>,
        out: StringBuilder, maxChars: Int, cancelled: AtomicBoolean?) {
        val n = stream.length
        var i = 0
        var inText = false
        val pendingToken = StringBuilder()
        while (i < n && out.length < maxChars) {
            if (cancelled != null && cancelled.get()) return
            val c = stream[i]
            if (c == '%') {
                while (i < n && stream[i] != '\n' && stream[i] != '\r') i++
                continue
            }
            if (c == '(') {
                if (inText) {
                    val lit = StringBuilder()
                    i = readLiteralString(stream, i + 1, lit)
                    pendingToken.setLength(0)
                    pendingToken.append(lit)
                } else {
                    i = readLiteralString(stream, i + 1, null)
                }
                continue
            }
            if (c == '<') {
                if (i + 1 < n && stream[i + 1] == '<') {
                    i += 2
                    continue
                }
                val close = stream.indexOf('>', i + 1)
                if (close > i) {
                    if (inText) {
                        val hex = stream.substring(i + 1, close)
                        pendingToken.setLength(0)
                        pendingToken.append(decodePdfHex(hex, toUnicode))
                    }
                    i = close + 1
                    continue
                }
                // Unclosed '<': skip past it so the parser always makes forward progress.
                i++
                continue
            }
            if (c == '[') {
                if (inText) {
                    val arr = StringBuilder()
                    i = readTextArray(stream, i + 1, toUnicode, arr)
                    pendingToken.setLength(0)
                    pendingToken.append(arr)
                } else {
                    // Graphics arrays (e.g. dash patterns `[3 3] 0 d`) appear outside BT..ET.
                    i++
                }
                continue
            }
            if (Character.isWhitespace(c) || c == '/' || isDelimiter(c)) {
                if (c == '/') {
                    i++
                    while (i < n && !isDelimiter(stream[i])) i++
                } else {
                    i++
                }
                continue
            }
            val start = i
            while (i < n && !isDelimiter(stream[i])) i++
            if (i == start) {
                // Defensive progress guard: never spin on any unexpected character.
                i++
                continue
            }
            val op = stream.substring(start, i)
            if (op == "BT") {
                inText = true
                pendingToken.setLength(0)
            } else if (op == "ET") {
                inText = false
                pendingToken.setLength(0)
                appendNewlineIfNeeded(out)
            } else if (inText) {
                if (op == "Tj" || op == "TJ") {
                    if (pendingToken.length > 0) {
                        out.append(pendingToken)
                        pendingToken.setLength(0)
                    }
                } else if (op == "'" || op == "\"") {
                    appendNewlineIfNeeded(out)
                    if (pendingToken.length > 0) {
                        out.append(pendingToken)
                        pendingToken.setLength(0)
                    }
                } else if (op == "T*" || op == "Td" || op == "TD" || op == "Tm") {
                    appendNewlineIfNeeded(out)
                }
            }
        }
    }

    @Suppress("LoopWithTooManyJumpStatements", "ReturnCount", "SwallowedException")
    // Mechanical conversion; preserves Java loop and ignored parse failure.
    private fun readTextArray(s: String, start: Int, toUnicode: MutableMap<Int, String>,
        out: StringBuilder): Int {
        val n = s.length
        var i = start
        while (i < n) {
            val c = s[i]
            if (c == ']') return i + 1
            if (c == '(') {
                i = readLiteralString(s, i + 1, out)
            } else if (c == '<') {
                val close = s.indexOf('>', i + 1)
                if (close < 0) return n
                out.append(decodePdfHex(s.substring(i + 1, close), toUnicode))
                i = close + 1
            } else if (c == '-' || (c >= '0' && c <= '9')) {
                val numStart = i
                i++
                while (i < n && ((s[i] >= '0' && s[i] <= '9') || s[i] == '.')) i++
                try {
                    val adjust = java.lang.Double.parseDouble(s.substring(numStart, i))
                    if (adjust <= -180.0 && out.length > 0 && out[out.length - 1] != ' ') {
                        out.append(' ')
                    }
                } catch (_: NumberFormatException) {
                }
            } else {
                i++
            }
        }
        return n
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth") // Mechanical; Java escape parsing.
    private fun readLiteralString(s: String, start: Int, out: StringBuilder?): Int {
        val n = s.length
        var i = start
        var depth = 1
        while (i < n && depth > 0) {
            val c = s[i]
            i++
            if (c == '\\' && i < n) {
                val esc = s[i]
                i++
                when (esc) {
                    'n' -> out?.append('\n')
                    'r' -> out?.append('\r')
                    't' -> out?.append('\t')
                    'b' -> out?.append('\b')
                    'f' -> out?.append('\u000C')
                    '(' -> out?.append('(')
                    ')' -> out?.append(')')
                    '\\' -> out?.append('\\')
                    '\r' -> if (i < n && s[i] == '\n') i++
                    '\n' -> Unit
                    else -> {
                        if (esc >= '0' && esc <= '7') {
                            var octalVal = esc - '0'
                            var digits = 0
                            while (digits < 2 && i < n) {
                                val oct = s[i]
                                if (oct < '0' || oct > '7') break
                                octalVal = (octalVal shl 3) + (oct - '0')
                                i++
                                digits++
                            }
                            out?.append((octalVal and 0xFF).toChar())
                        } else {
                            out?.append(esc)
                        }
                    }
                }
            } else if (c == '(') {
                depth++
                out?.append('(')
            } else if (c == ')') {
                depth--
                if (depth > 0) out?.append(')')
            } else {
                out?.append(c)
            }
        }
        return i
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    // Mechanical conversion; preserves Java hex decoding branches.
    private fun decodePdfHex(rawHex: String, toUnicode: Map<Int, String>?): String {
        val clean = StringBuilder(rawHex.length)
        for (i in rawHex.indices) {
            val c = rawHex[i]
            if (!Character.isWhitespace(c)) clean.append(c)
        }
        if (clean.length == 0) return ""
        if ((clean.length and 1) == 1) clean.append('0')
        val hex = clean.toString()
        if (hex.length >= 4 && hex.regionMatches(0, "FEFF", 0, 4, ignoreCase = true)) {
            return decodeUnicodeHex(hex.substring(4))
        }
        if (toUnicode != null && toUnicode.isNotEmpty()) {
            // Try 2-byte codes first if length is even number of 4-hex chunks and matches map
            if (hex.length % 4 == 0) {
                val mapped2 = StringBuilder()
                var anyHit = false
                var i = 0
                while (i + 4 <= hex.length) {
                    val code = parseHexInt(hex.substring(i, i + 4))
                    if (code != null && toUnicode.containsKey(code)) {
                        mapped2.append(toUnicode[code])
                        anyHit = true
                    } else if (code != null && code >= 0x20 && code <= 0x7E) {
                        mapped2.append(code.toChar())
                    }
                    i += 4
                }
                if (anyHit) return mapped2.toString()
            }
            val mapped1 = StringBuilder()
            var anyHit = false
            var i = 0
            while (i + 2 <= hex.length) {
                val code = parseHexInt(hex.substring(i, i + 2))
                if (code != null && toUnicode.containsKey(code)) {
                    mapped1.append(toUnicode[code])
                    anyHit = true
                } else if (code != null && code >= 0x20 && code <= 0x7E) {
                    mapped1.append(code.toChar())
                }
                i += 2
            }
            if (anyHit) return mapped1.toString()
        }
        val ascii = StringBuilder(hex.length / 2)
        var i = 0
        while (i + 2 <= hex.length) {
            val b = parseHexInt(hex.substring(i, i + 2))
            if (b != null && (b >= 0x20 || b == '\n'.code || b == '\r'.code || b == '\t'.code)) {
                ascii.append(b.toChar())
            }
            i += 2
        }
        return ascii.toString()
    }

    private fun decodeUnicodeHex(hex: String): String {
        val out = StringBuilder()
        if (hex.length >= 4 && hex.length % 4 == 0) {
            var i = 0
            while (i + 4 <= hex.length) {
                val cp = parseHexInt(hex.substring(i, i + 4))
                if (cp != null && cp > 0) out.append(cp.toChar())
                i += 4
            }
        } else if (hex.length >= 2 && hex.length % 2 == 0) {
            var i = 0
            while (i + 2 <= hex.length) {
                val b = parseHexInt(hex.substring(i, i + 2))
                if (b != null && b > 0) out.append(b.toChar())
                i += 2
            }
        }
        return out.toString()
    }

    private fun parseHexInt(hex: String): Int? {
        return try {
            Integer.parseInt(hex.trim { it <= ' ' }, 16)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @Suppress("LoopWithTooManyJumpStatements", "ReturnCount")
    // Mechanical conversion; preserves Java inflate loop and guards.
    private fun inflateBounded(data: ByteArray, offset: Int, length: Int, maxOutput: Int,
        cancelled: AtomicBoolean?): ByteArray? {
        if (length <= 0 || maxOutput <= 0) return null
        val inflater = Inflater()
        try {
            inflater.setInput(data, offset, length)
            val out = ByteArrayOutputStream(minOf(length * 3, 16384))
            val buf = ByteArray(4096)
            var zeroProgress = 0
            while (!inflater.finished()) {
                if (cancelled != null && cancelled.get()) return null
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    zeroProgress++
                    if (zeroProgress > 4) break
                    continue
                }
                zeroProgress = 0
                if (out.size() + n > maxOutput) {
                    out.write(buf, 0, maxOf(0, maxOutput - out.size()))
                    break
                }
                out.write(buf, 0, n)
            }
            return if (out.size() == 0) null else out.toByteArray()
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    @Suppress("LoopWithTooManyJumpStatements") // Mechanical conversion; preserves Java loop.
    private fun indexOfToken(text: String, token: String, fromIndex: Int): Int {
        var idx = fromIndex
        val len = token.length
        while (true) {
            idx = text.indexOf(token, idx)
            if (idx < 0) break
            val leftOk = idx == 0 || isDelimiter(text[idx - 1])
            val rightOk = idx + len >= text.length ||
                text[idx + len] == '\r' || text[idx + len] == '\n'
            if (leftOk && rightOk) return idx
            idx += len
        }
        return -1
    }

    @Suppress("ComplexCondition") // Mechanical conversion; preserves Java delimiter set.
    private fun isDelimiter(c: Char): Boolean =
        Character.isWhitespace(c) || c == '(' || c == ')' || c == '<' || c == '>' ||
            c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%'

    private fun appendNewlineIfNeeded(out: StringBuilder) {
        if (out.length > 0 && out[out.length - 1] != '\n') {
            out.append('\n')
        }
    }

    private fun normalizeWhitespace(raw: String, maxChars: Int): String {
        val out = StringBuilder(minOf(raw.length, maxChars))
        var newlines = 0
        var lastSpace = false
        var i = 0
        while (i < raw.length && out.length < maxChars) {
            val c = raw[i]
            i++
            if (c == '\r') continue
            if (c == '\n') {
                if (newlines < 2 && out.length > 0) {
                    out.append('\n')
                    newlines++
                }
                lastSpace = false
            } else if (c == '\t' || c == ' ') {
                if (!lastSpace && out.length > 0 && newlines == 0) {
                    out.append(' ')
                    lastSpace = true
                }
            } else if (c.code >= 0x20 && c.code != 0x7f) {
                out.append(c)
                newlines = 0
                lastSpace = false
            }
        }
        return out.toString().trim { it <= ' ' }
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java early return.
    @Throws(IOException::class)
    private fun readAllBytes(file: File, expectedLen: Int): ByteArray {
        val out = ByteArray(expectedLen)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < expectedLen) {
                val n = input.read(out, offset, expectedLen - offset)
                if (n < 0) break
                offset += n
            }
            if (offset == expectedLen) return out
            val trimmed = ByteArray(offset)
            System.arraycopy(out, 0, trimmed, 0, offset)
            return trimmed
        }
    }
}
