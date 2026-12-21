@file:Suppress(
    "ReturnCount", "CyclomaticComplexMethod", "TooManyFunctions",
    "LoopWithTooManyJumpStatements", "LongParameterList",
    "TooGenericExceptionCaught", "SwallowedException",
)
package com.notcherry.lfm3pocket

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Parsed detail transcription of a physical note (issue #583 PR4).
 * [title] is the model's guess or null — the parser never invents one;
 * [lines] are verbatim with `[?]` illegible spans preserved; [dates] are
 * re-extracted deterministically by [MirageDateExtraction] from the lines,
 * plus model-declared entries that parse as a real calendar date on their
 * own — a hallucinated DATES entry that does not parse creates nothing.
 */
data class NoteTranscription(
    val title: String?,
    val lines: List<String>,
    val dates: List<ExtractedDate>,
    val declaredDates: List<String> = emptyList(),
    val truncated: Boolean = false,
) {
    val uncertainLineIndexes: List<Int>
        get() = lines.indices.filter { lines[it].contains("[?]") }

    val uncertainCount: Int
        get() = lines.sumOf { line -> line.split("[?]").size - 1 }

    /** Note title: model guess, else first line, else [fallback]. */
    fun noteTitle(fallback: String): String =
        title?.takeIf { it.isNotBlank() }
            ?: lines.firstOrNull { it.isNotBlank() }
                ?.removePrefix("- ")?.trim()?.take(80)
                ?.takeIf { it.isNotBlank() }
            ?: fallback

    /**
     * Editable Markdown for the approval card / `note_create`. The title
     * heading is skipped when it merely repeats the first line; extracted
     * dates get their own section with the raw span they came from.
     */
    fun toMarkdown(annotatedLines: List<String> = lines): String {
        val body = StringBuilder()
        val heading = title?.trim().orEmpty()
        val firstLine = annotatedLines.firstOrNull { it.isNotBlank() }
            ?.removePrefix("- ")?.trim().orEmpty()
        if (heading.isNotEmpty() && !heading.equals(firstLine, ignoreCase = true)) {
            body.append("# ").append(heading).append("\n\n")
        }
        body.append(annotatedLines.joinToString("\n").trim())
        if (dates.isNotEmpty()) {
            body.append("\n\n## Dates\n")
            for (date in dates) {
                body.append("- ").append(date.iso())
                if (date.raw.isNotBlank() && date.raw != date.iso()) {
                    body.append(" (").append(date.raw).append(")")
                }
                if (date.ambiguous) body.append(" [?]")
                body.append('\n')
            }
        }
        return body.toString().trim()
    }
}

sealed class NoteTranscriptionResult {
    data class Success(val transcription: NoteTranscription) : NoteTranscriptionResult()
    data class Error(val message: String) : NoteTranscriptionResult()
}

/**
 * Tolerant parser for the transcription schema [MirageDetailPrompt] asks
 * Omni for (issue #583 PR4):
 *
 * ```
 * TITLE: <guess or empty>
 * LINES:
 * - <verbatim line, [?] for illegible spans>
 * DATES:
 * - <date as written>
 * ```
 *
 * Polish headers (TYTUŁ/LINIE/DATY), a JSON object with title/lines/dates,
 * and plain verbatim text (no schema at all) are also accepted, because a
 * small model drifting off-schema must degrade to a usable draft, not lose
 * the note. Empty input is the only hard error.
 */
object NoteTranscriptionParser {
    const val MAX_LINES = 200
    const val MAX_LINE_CHARS = 500
    const val MAX_TITLE_CHARS = 120

    private val TITLE_HEADER = Regex(
        """(?iu)^(title|tytuł|tytul)\s*:\s*(.*)$""",
    )
    private val LINES_HEADER = Regex(
        """(?iu)^(lines|linie|treść|tresc|transcription|transkrypcja)\s*:?\s*$""",
    )
    private val DATES_HEADER = Regex(
        """(?i)^(dates|daty|terminy)\s*:?\s*$""",
    )
    private val BULLET = Regex("""^[-*•]\s+(.*)$""")
    private val NUMBERED = Regex("""^(\d{1,3}[.)])\s+(.*)$""")

    fun parse(
        raw: String?,
        reference: LocalDate? = null,
    ): NoteTranscriptionResult {
        val text = stripCodeFence(raw?.trim().orEmpty())
        if (text.isEmpty()) {
            return NoteTranscriptionResult.Error("Empty transcription")
        }
        if (text.startsWith("{")) {
            parseJson(text, reference)?.let { return it }
            // Malformed JSON falls through to the plain-text reading.
        }
        return parseSchemaOrPlain(text, reference)
    }

    private fun parseSchemaOrPlain(
        text: String,
        reference: LocalDate?,
    ): NoteTranscriptionResult {
        var title: String? = null
        val lines = ArrayList<String>()
        val declared = ArrayList<String>()
        var section = Section.PLAIN
        var sawSchema = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val titleMatch = TITLE_HEADER.find(line)
            when {
                titleMatch != null -> {
                    sawSchema = true
                    title = titleMatch.groupValues[2].trim()
                        .take(MAX_TITLE_CHARS).ifEmpty { null }
                    section = Section.PLAIN
                }
                LINES_HEADER.matches(line) -> {
                    sawSchema = true
                    section = Section.LINES
                }
                DATES_HEADER.matches(line) -> {
                    sawSchema = true
                    section = Section.DATES
                }
                line.isEmpty() -> Unit
                section == Section.DATES -> declared.add(stripBullet(line))
                else -> lines.add(normaliseLine(line))
            }
        }
        if (!sawSchema && lines.isEmpty()) {
            return NoteTranscriptionResult.Error("No transcription lines")
        }
        return success(title, lines, declared, reference)
    }

    @Suppress("SwallowedException", "TooGenericExceptionCaught")
    private fun parseJson(
        text: String,
        reference: LocalDate?,
    ): NoteTranscriptionResult? {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject ?: return null
        } catch (failure: Exception) {
            return null
        }
        val title = (root["title"] as? JsonPrimitive)?.content
            ?.trim()?.take(MAX_TITLE_CHARS)?.ifEmpty { null }
        val lines = stringList(root["lines"]).map { normaliseLine(it.trim()) }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val declared = stringList(root["dates"])
        return success(title, lines, declared, reference)
    }

    private fun stringList(element: kotlinx.serialization.json.JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { (it as? JsonPrimitive)?.content }
    }

    private fun success(
        title: String?,
        rawLines: List<String>,
        declared: List<String>,
        reference: LocalDate?,
    ): NoteTranscriptionResult {
        val kept = rawLines.filter { it.isNotBlank() }
        if (kept.isEmpty()) {
            return NoteTranscriptionResult.Error("No transcription lines")
        }
        var truncated = kept.size > MAX_LINES
        val lines = kept.take(MAX_LINES).map { line ->
            if (line.length > MAX_LINE_CHARS) {
                truncated = true
                line.take(MAX_LINE_CHARS).trimEnd() + " [?]"
            } else {
                line
            }
        }
        val dates = mergeDates(lines, declared, reference)
        return NoteTranscriptionResult.Success(
            NoteTranscription(
                title = title,
                lines = lines,
                dates = dates,
                declaredDates = declared,
                truncated = truncated,
            ),
        )
    }

    /**
     * Dates from the verbatim lines first (document order), then declared
     * entries that parse on their own and add a new date+time.
     */
    private fun mergeDates(
        lines: List<String>,
        declared: List<String>,
        reference: LocalDate?,
    ): List<ExtractedDate> {
        val merged = ArrayList(MirageDateExtraction.extract(lines, reference))
        val seen = merged.map { it.date to it.time }.toMutableSet()
        for (entry in declared) {
            for (date in MirageDateExtraction.extract(listOf(entry), reference)) {
                // Declared entry without time restating a line date is same event.
                val restates = date.time == null && merged.any { it.date == date.date }
                if (!restates && seen.add(date.date to date.time)) {
                    merged.add(date.copy(lineIndex = -1))
                }
            }
        }
        return merged.take(MirageDateExtraction.MAX_DATES)
    }

    /** Bullets normalise to `- `, numbering is kept, plain lines stay plain. */
    private fun normaliseLine(line: String): String {
        BULLET.find(line)?.let { return "- " + it.groupValues[1].trim() }
        NUMBERED.find(line)?.let {
            return it.groupValues[1] + " " + it.groupValues[2].trim()
        }
        return line.removePrefix("#").trim()
    }

    private fun stripBullet(line: String): String =
        BULLET.find(line)?.groupValues?.get(1)?.trim() ?: line

    private fun stripCodeFence(text: String): String {
        if (!text.startsWith("```")) return text
        return text.removePrefix("```")
            .removePrefix("json").removePrefix("JSON")
            .trim()
            .removeSuffix("```")
            .trim()
    }

    private enum class Section { PLAIN, LINES, DATES }
}
