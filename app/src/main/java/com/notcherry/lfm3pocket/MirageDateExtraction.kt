@file:Suppress(
    "ReturnCount", "CyclomaticComplexMethod", "TooManyFunctions",
    "LoopWithTooManyJumpStatements", "LongParameterList",
    "TooGenericExceptionCaught", "SwallowedException",
)
package com.notcherry.lfm3pocket

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * One deterministically extracted date (issue #583 PR4). [raw] is the exact
 * OCR/transcription span it came from; [ambiguous] marks readings code
 * cannot settle alone (slash dates, bare weekdays) so the approval card —
 * not a guess — decides; [inferredYear] marks year-less dates resolved
 * against the caller's reference date.
 */
data class ExtractedDate(
    val date: LocalDate,
    val time: LocalTime?,
    val raw: String,
    val lineIndex: Int,
    val ambiguous: Boolean = false,
    val inferredYear: Boolean = false,
) {
    /** ISO form for prompts/cards: `2027-05-12` or `2027-05-12 18:00`. */
    fun iso(): String = if (time == null) date.toString() else "$date $time"
}

/**
 * Deterministic date extraction from OCR/transcription lines (issue #583
 * PR4). Code extracts, the model never invents: ISO, dotted/slashed/dashed
 * day-first (PL/EU), Polish and English month names, optional HH:MM time
 * trailing the date, and — only when the caller supplies a reference date —
 * year-less dates and relative words (jutro/tomorrow, weekday names).
 * Invalid calendar dates (31.02) are rejected, never rolled over.
 * Results are in document order, deduped by date+time, capped.
 */
object MirageDateExtraction {
    const val MAX_DATES = 20
    private const val MIN_YEAR = 1900
    private const val MAX_YEAR = 2100

    private val ISO = Regex(
        """(?<!\d)(\d{4})-(\d{1,2})-(\d{1,2})(?:[T ](\d{1,2}):(\d{2}))?(?!\d)""",
    )
    private val DMY = Regex(
        """(?<!\d)(\d{1,2})([./-])(\d{1,2})\2(\d{4})(?!\d)""",
    )
    private val DM_YEARLESS = Regex(
        """(?<!\d)(\d{1,2})\.(\d{1,2})\.(?!\d)|(?<!\d)(\d{1,2})/(\d{1,2})(?![/\d])""",
    )
    private val TRAILING_TIME = Regex(
        """^\s*(?:,|o|at|godz\.?|godzinie)?\s*(\d{1,2}):(\d{2})(?!\d)""",
        RegexOption.IGNORE_CASE,
    )

    private val PL_MONTHS = mapOf(
        "stycznia" to 1, "styczeń" to 1, "sty" to 1,
        "lutego" to 2, "luty" to 2, "lut" to 2,
        "marca" to 3, "marzec" to 3, "mar" to 3,
        "kwietnia" to 4, "kwiecień" to 4, "kwi" to 4,
        "maja" to 5, "maj" to 5,
        "czerwca" to 6, "czerwiec" to 6, "cze" to 6,
        "lipca" to 7, "lipiec" to 7, "lip" to 7,
        "sierpnia" to 8, "sierpień" to 8, "sie" to 8,
        "września" to 9, "wrzesień" to 9, "wrz" to 9,
        "października" to 10, "październik" to 10, "paź" to 10,
        "listopada" to 11, "listopad" to 11, "lis" to 11,
        "grudnia" to 12, "grudzień" to 12, "gru" to 12,
    )
    private val EN_MONTHS = mapOf(
        "january" to 1, "jan" to 1, "february" to 2, "feb" to 2,
        "march" to 3, "mar" to 3, "april" to 4, "apr" to 4,
        "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7,
        "august" to 8, "aug" to 8, "september" to 9, "sep" to 9, "sept" to 9,
        "october" to 10, "oct" to 10, "november" to 11, "nov" to 11,
        "december" to 12, "dec" to 12,
    )
    private val MONTHS: Map<String, Int> = PL_MONTHS + EN_MONTHS
    private val MONTH_NAME = MONTHS.keys.sortedByDescending { it.length }
        .joinToString("|") { Regex.escape(it) }
    private val DAY_MONTH_YEAR = Regex(
        """(?<!\d)(\d{1,2})(?:st|nd|rd|th|\.)?\s+($MONTH_NAME)\.?\s+(\d{4})(?!\d)""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_DAY_YEAR = Regex(
        """(?<![\p{L}])($MONTH_NAME)\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})(?!\d)""",
        RegexOption.IGNORE_CASE,
    )
    private val DAY_MONTH_YEARLESS = Regex(
        """(?<!\d)(\d{1,2})(?:st|nd|rd|th|\.)?\s+($MONTH_NAME)\.?(?!\s+\d{4})""" +
            """(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )

    private val WEEKDAYS = mapOf(
        "poniedziałek" to DayOfWeek.MONDAY, "monday" to DayOfWeek.MONDAY,
        "wtorek" to DayOfWeek.TUESDAY, "tuesday" to DayOfWeek.TUESDAY,
        "środę" to DayOfWeek.WEDNESDAY, "środa" to DayOfWeek.WEDNESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY,
        "czwartek" to DayOfWeek.THURSDAY, "thursday" to DayOfWeek.THURSDAY,
        "piątek" to DayOfWeek.FRIDAY, "friday" to DayOfWeek.FRIDAY,
        "sobotę" to DayOfWeek.SATURDAY, "sobota" to DayOfWeek.SATURDAY,
        "saturday" to DayOfWeek.SATURDAY,
        "niedzielę" to DayOfWeek.SUNDAY, "niedziela" to DayOfWeek.SUNDAY,
        "sunday" to DayOfWeek.SUNDAY,
    )
    private val RELATIVE = mapOf(
        "dziś" to 0L, "dzisiaj" to 0L, "today" to 0L,
        "jutro" to 1L, "tomorrow" to 1L, "pojutrze" to 2L,
    )

    private data class Candidate(
        val start: Int,
        val end: Int,
        val date: LocalDate,
        val time: LocalTime?,
        val ambiguous: Boolean,
        val inferredYear: Boolean,
    )

    /**
     * Extracts dates from [lines]. [reference] (usually today) enables
     * year-less and relative forms; without it only fully-dated forms match,
     * which keeps stored-observation scans reproducible.
     */
    fun extract(lines: List<String>, reference: LocalDate? = null): List<ExtractedDate> {
        val out = ArrayList<ExtractedDate>()
        val seen = HashSet<Pair<LocalDate, LocalTime?>>()
        for ((index, line) in lines.withIndex()) {
            for (candidate in candidatesIn(line, reference)) {
                val key = candidate.date to candidate.time
                if (!seen.add(key)) continue
                out.add(
                    ExtractedDate(
                        date = candidate.date,
                        time = candidate.time,
                        raw = line.substring(candidate.start, candidate.end).trim(),
                        lineIndex = index,
                        ambiguous = candidate.ambiguous,
                        inferredYear = candidate.inferredYear,
                    ),
                )
                if (out.size >= MAX_DATES) return out
            }
        }
        return out
    }

    /** First extracted date in document order, or null. */
    fun first(lines: List<String>, reference: LocalDate? = null): ExtractedDate? =
        extract(lines, reference).firstOrNull()

    @Suppress("LongMethod") // One scanner per date shape, kept in reading order.
    private fun candidatesIn(line: String, reference: LocalDate?): List<Candidate> {
        val found = ArrayList<Candidate>()
        for (match in ISO.findAll(line)) {
            val date = validDate(
                match.groupValues[1].toInt(),
                match.groupValues[2].toInt(),
                match.groupValues[3].toInt(),
            ) ?: continue
            val time = validTime(match.groupValues[4], match.groupValues[5])
                ?: trailingTime(line, match.range.last + 1)
            found.add(candidate(line, match, date, time))
        }
        for (match in DMY.findAll(line)) {
            val day = match.groupValues[1].toInt()
            val month = match.groupValues[3].toInt()
            val date = validDate(match.groupValues[4].toInt(), month, day) ?: continue
            val ambiguous = match.groupValues[2] == "/" &&
                day <= 12 && month <= 12 && day != month
            found.add(
                candidate(
                    line, match, date,
                    trailingTime(line, match.range.last + 1),
                    ambiguous = ambiguous,
                ),
            )
        }
        for (match in DAY_MONTH_YEAR.findAll(line)) {
            val month = MONTHS[match.groupValues[2].lowercase()] ?: continue
            val date = validDate(
                match.groupValues[3].toInt(), month, match.groupValues[1].toInt(),
            ) ?: continue
            found.add(
                candidate(line, match, date, trailingTime(line, match.range.last + 1)),
            )
        }
        for (match in MONTH_DAY_YEAR.findAll(line)) {
            val month = MONTHS[match.groupValues[1].lowercase()] ?: continue
            val date = validDate(
                match.groupValues[3].toInt(), month, match.groupValues[2].toInt(),
            ) ?: continue
            found.add(
                candidate(line, match, date, trailingTime(line, match.range.last + 1)),
            )
        }
        if (reference != null) {
            found.addAll(yearlessIn(line, reference))
            found.addAll(relativeIn(line, reference))
        }
        // Document order; at the same start the longest span wins, overlaps drop.
        val sorted = found.sortedWith(
            compareBy<Candidate> { it.start }.thenByDescending { it.end },
        )
        val kept = ArrayList<Candidate>()
        var coveredUntil = -1
        for (candidate in sorted) {
            if (candidate.start < coveredUntil) continue
            kept.add(candidate)
            coveredUntil = candidate.end
        }
        return kept
    }

    private fun yearlessIn(line: String, reference: LocalDate): List<Candidate> {
        val found = ArrayList<Candidate>()
        for (match in DM_YEARLESS.findAll(line)) {
            val dayText = match.groupValues[1].ifEmpty { match.groupValues[3] }
            val monthText = match.groupValues[2].ifEmpty { match.groupValues[4] }
            val date = inferredDate(
                reference, monthText.toInt(), dayText.toInt(),
            ) ?: continue
            found.add(
                candidate(
                    line, match, date,
                    trailingTime(line, match.range.last + 1),
                    // A bare 1/2 can be a fraction; the card must confirm it.
                    ambiguous = match.value.contains("/"),
                    inferredYear = true,
                ),
            )
        }
        for (match in DAY_MONTH_YEARLESS.findAll(line)) {
            val month = MONTHS[match.groupValues[2].lowercase()] ?: continue
            val date = inferredDate(
                reference, month, match.groupValues[1].toInt(),
            ) ?: continue
            found.add(
                candidate(
                    line, match, date,
                    trailingTime(line, match.range.last + 1),
                    inferredYear = true,
                ),
            )
        }
        return found
    }

    private fun relativeIn(line: String, reference: LocalDate): List<Candidate> {
        val found = ArrayList<Candidate>()
        val lower = line.lowercase()
        for ((word, offset) in RELATIVE) {
            for (match in wordRegex(word).findAll(lower)) {
                found.add(
                    candidate(
                        line, match, reference.plusDays(offset),
                        trailingTime(line, match.range.last + 1),
                    ),
                )
            }
        }
        for ((word, weekday) in WEEKDAYS) {
            for (match in wordRegex(word).findAll(lower)) {
                val ahead = (weekday.value - reference.dayOfWeek.value + 7) % 7
                found.add(
                    candidate(
                        line, match, reference.plusDays(ahead.toLong()),
                        trailingTime(line, match.range.last + 1),
                        ambiguous = true,
                    ),
                )
            }
        }
        return found
    }

    private fun wordRegex(word: String): Regex =
        Regex("""(?<![\p{L}])${Regex.escape(word)}(?![\p{L}])""")

    private fun candidate(
        line: String,
        match: MatchResult,
        date: LocalDate,
        time: LocalTime?,
        ambiguous: Boolean = false,
        inferredYear: Boolean = false,
    ): Candidate {
        // Extend the raw span over a trailing time the date pattern did not eat.
        var end = match.range.last + 1
        if (time != null && !match.value.contains(":")) {
            TRAILING_TIME.find(line.substring(end))?.let { end += it.range.last + 1 }
        }
        return Candidate(match.range.first, end, date, time, ambiguous, inferredYear)
    }

    private fun trailingTime(line: String, from: Int): LocalTime? {
        if (from >= line.length) return null
        val match = TRAILING_TIME.find(line.substring(from)) ?: return null
        return validTime(match.groupValues[1], match.groupValues[2])
    }

    private fun validTime(hour: String, minute: String): LocalTime? {
        val h = hour.toIntOrNull() ?: return null
        val m = minute.toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return LocalTime.of(h, m)
    }

    @Suppress("SwallowedException") // Invalid calendar date = not a date.
    private fun validDate(year: Int, month: Int, day: Int): LocalDate? {
        if (year !in MIN_YEAR..MAX_YEAR) return null
        return try {
            LocalDate.of(year, month, day)
        } catch (invalid: Exception) {
            null
        }
    }

    /** Year-less date in the reference year, rolled forward if already past. */
    private fun inferredDate(reference: LocalDate, month: Int, day: Int): LocalDate? {
        val thisYear = validDate(reference.year, month, day) ?: return null
        return if (thisYear.isBefore(reference)) {
            validDate(reference.year + 1, month, day)
        } else {
            thisYear
        }
    }
}
