package com.notcherry.lfm3pocket

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Reads SAF-selected document bytes into bounded text for prompt context. */
internal object DocumentAttachmentReader {
    const val MAX_TEXT_BYTES = 512L * 1024L
    const val MAX_PDF_BYTES = 8L * 1024L * 1024L
    const val MAX_EXTRACTED_CHARS = 16000
    const val MAX_FILES = 4

    internal class Result private constructor(
        displayName: String?,
        text: String?,
        error: String?,
        noExtractableText: Boolean,
        val coverage: PdfCoverage? = null,
    ) {
        @JvmField
        val displayName: String = displayName ?: "document"

        @JvmField
        val text: String? = text

        @JvmField
        val error: String? = error

        @JvmField
        val noExtractableText: Boolean = noExtractableText

        fun isOk(): Boolean = error == null

        companion object {
            @JvmStatic
            fun ok(displayName: String?, text: String?): Result =
                Result(displayName, text, null, false)

            @JvmStatic
            fun ok(displayName: String?, text: String?, coverage: PdfCoverage?): Result =
                Result(displayName, text, null, false, coverage)

            @JvmStatic
            fun error(displayName: String?, error: String?): Result =
                Result(displayName, null, error, false)

            @JvmStatic
            fun noExtractablePdfText(displayName: String?, error: String?): Result =
                Result(displayName, null, error, true)
        }
    }

    @JvmStatic
    fun read(file: File?, displayName: String?, mimeType: String?): Result =
        read(file, displayName, mimeType, null)

    @JvmStatic
    fun read(
        file: File?,
        displayName: String?,
        mimeType: String?,
        cancelled: AtomicBoolean?,
    ): Result {
        // Java evaluated file.getName() here before the null check below, so a null
        // file with a null/blank displayName threw NullPointerException; keep that.
        val name = if (displayName == null || displayName.trim { it <= ' ' }.isEmpty()) {
            (file ?: throw NullPointerException()).name
        } else {
            displayName.trim { it <= ' ' }
        }
        if (cancelled != null && cancelled.get()) {
            return Result.error(name, "Document import cancelled.")
        }
        if (file == null || !file.isFile) {
            return Result.error(name, "Selected file could not be read.")
        }
        val mime = mimeType?.lowercase(Locale.ROOT) ?: ""
        val lowerName = name.lowercase(Locale.ROOT)

        if (isPdf(mime, lowerName)) {
            if (file.length() > MAX_PDF_BYTES) {
                return Result.error(name, "This PDF is too large to attach.")
            }
            try {
                val pdfBytes = file.readBytes()
                val extracted = PdfTextExtractor.extract(pdfBytes, MAX_EXTRACTED_CHARS, cancelled)
                if (cancelled != null && cancelled.get()) {
                    return Result.error(name, "Document import cancelled.")
                }
                if (extracted == null || extracted.trim { it <= ' ' }.isEmpty()) {
                    return Result.noExtractablePdfText(
                        name,
                        "No extractable text found in this PDF (it may be scanned, image-only, " +
                            "or encrypted). Attach a text file or render pages as images for vision.",
                    )
                }
                val coverage = PdfCoverageAnalyzer.analyze(pdfBytes, cancelled)
                if (cancelled != null && cancelled.get()) {
                    return Result.error(name, "Document import cancelled.")
                }
                val withCoverage = coverage.promptLine() + "\n" + extracted.trim { it <= ' ' }
                return Result.ok(name, withCoverage, coverage)
            } catch (_: IOException) {
                return Result.error(name, "Could not read this PDF file.")
            } catch (_: OutOfMemoryError) {
                return Result.error(name, "This PDF is too large to attach.")
            }
        }
        if (!isSupportedText(mime, lowerName)) {
            return Result.error(name, "Unsupported file type. Attach a plain text file.")
        }
        if (file.length() > MAX_TEXT_BYTES) {
            return Result.error(name, "This file is too large to attach.")
        }
        try {
            val text = readText(file, MAX_EXTRACTED_CHARS + 1)
            if (text.trim { it <= ' ' }.isEmpty()) {
                return Result.error(name, "This file does not contain readable text.")
            }
            var trimmed = text.trim { it <= ' ' }
            if (trimmed.length > MAX_EXTRACTED_CHARS) {
                trimmed = trimmed.substring(0, MAX_EXTRACTED_CHARS).trim { it <= ' ' }
            }
            if (looksBinary(trimmed)) {
                return Result.error(name, "Unsupported file type. Attach a plain text file.")
            }
            return Result.ok(name, trimmed)
        } catch (_: IOException) {
            return Result.error(name, "Could not read this file.")
        } catch (_: OutOfMemoryError) {
            return Result.error(name, "This file is too large to attach.")
        }
    }

    @JvmStatic
    fun isPdfMimeOrName(mimeType: String?, name: String?): Boolean {
        val mime = mimeType?.lowercase(Locale.ROOT) ?: ""
        val lowerName = name?.lowercase(Locale.ROOT) ?: ""
        return "application/pdf" == mime || lowerName.endsWith(".pdf")
    }

    private fun isPdf(mime: String, lowerName: String): Boolean =
        "application/pdf" == mime || lowerName.endsWith(".pdf")

    private fun isSupportedText(mime: String, lowerName: String): Boolean {
        if (mime.startsWith("text/")) return true
        if ("application/json" == mime || "application/xml" == mime ||
            "application/xhtml+xml" == mime || "application/javascript" == mime ||
            "application/x-javascript" == mime || "application/yaml" == mime ||
            "application/x-yaml" == mime || "application/csv" == mime ||
            "application/sql" == mime
        ) {
            return true
        }
        return lowerName.endsWith(".txt") || lowerName.endsWith(".md") ||
            lowerName.endsWith(".markdown") || lowerName.endsWith(".csv") ||
            lowerName.endsWith(".json") || lowerName.endsWith(".xml") ||
            lowerName.endsWith(".html") || lowerName.endsWith(".htm") ||
            lowerName.endsWith(".log") || lowerName.endsWith(".yaml") ||
            lowerName.endsWith(".yml") || lowerName.endsWith(".ini") ||
            lowerName.endsWith(".cfg") || lowerName.endsWith(".conf") ||
            lowerName.endsWith(".properties") || lowerName.endsWith(".java") ||
            lowerName.endsWith(".kt") || lowerName.endsWith(".js") ||
            lowerName.endsWith(".ts") || lowerName.endsWith(".py") ||
            lowerName.endsWith(".sh") || lowerName.endsWith(".c") ||
            lowerName.endsWith(".cpp") || lowerName.endsWith(".h") ||
            lowerName.endsWith(".rs") || lowerName.endsWith(".go")
    }

    @Throws(IOException::class)
    private fun readText(file: File, maxChars: Int): String {
        val charset = StandardCharsets.UTF_8
        FileInputStream(file).use { input ->
            BufferedReader(InputStreamReader(input, charset)).use { reader ->
                val out = StringBuilder(minOf(maxChars, 8192))
                val buffer = CharArray(4096)
                while (true) {
                    val n = reader.read(buffer)
                    if (n == -1) break
                    val remaining = maxChars - out.length
                    if (remaining <= 0) break
                    out.append(buffer, 0, minOf(n, remaining))
                    if (out.length >= maxChars) break
                }
                return out.toString()
            }
        }
    }

    private fun looksBinary(text: String): Boolean {
        var controls = 0
        val checked = minOf(text.length, 512)
        for (i in 0 until checked) {
            val c = text[i]
            if (c == '\n' || c == '\r' || c == '\t') continue
            if (c.code < 0x20 || c.code == 0x7f) controls++
        }
        return checked > 0 && controls * 10 > checked
    }
}
