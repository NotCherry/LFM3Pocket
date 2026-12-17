package com.notcherry.lfm3pocket

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Deterministic PL/EN date+time parsing for voice capture (spec §2).
 *
 * The model never parses dates: "jutro", "w przyszły piątek", "tomorrow",
 * "next Friday" and clock times are resolved here so the Approve card can
 * show the exact moment that will be saved. Unrecognized input returns null
 * and the classifier falls back to a user choice instead of guessing.
 *
 * Conventions (shown on the card, so a wrong pick is visible before saving):
 * - plain weekday ("w piątek" / "on Friday") = nearest such day, today included;
 * - "next Friday" / "w przyszły piątek" = that weekday in the next calendar week;
 * - a date with no time defaults to 09:00 with [CaptureWhen.hasTime] false
 *   (calendar events then become all-day);
 * - a time with no date means today, or tomorrow once that time has passed.
 */
data class CaptureWhen(
    val dateTime: ZonedDateTime,
    val hasTime: Boolean,
    /** Original transcript fragments that expressed the date/time, for title cleanup. */
    val matchedParts: List<String>,
)

private val WEEKDAYS: Map<String, DayOfWeek> = mapOf(
    "poniedzialek" to DayOfWeek.MONDAY, "monday" to DayOfWeek.MONDAY,
    "wtorek" to DayOfWeek.TUESDAY, "tuesday" to DayOfWeek.TUESDAY,
    "srode" to DayOfWeek.WEDNESDAY, "sroda" to DayOfWeek.WEDNESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
    "czwartek" to DayOfWeek.THURSDAY, "thursday" to DayOfWeek.THURSDAY,
    "piatek" to DayOfWeek.FRIDAY, "friday" to DayOfWeek.FRIDAY,
    "sobote" to DayOfWeek.SATURDAY, "sobota" to DayOfWeek.SATURDAY, "saturday" to DayOfWeek.SATURDAY,
    "niedziele" to DayOfWeek.SUNDAY, "niedziela" to DayOfWeek.SUNDAY, "sunday" to DayOfWeek.SUNDAY,
)

private val MONTHS: Map<String, Int> = mapOf(
    "stycznia" to 1, "january" to 1, "lutego" to 2, "february" to 2, "marca" to 3, "march" to 3,
    "kwietnia" to 4, "april" to 4, "maja" to 5, "may" to 5, "czerwca" to 6, "june" to 6,
    "lipca" to 7, "july" to 7, "sierpnia" to 8, "august" to 8, "wrzesnia" to 9, "september" to 9,
    "pazdziernika" to 10, "october" to 10, "listopada" to 11, "november" to 11,
    "grudnia" to 12, "december" to 12,
)

private val WORD_NUMBERS: Map<String, Long> = mapOf(
    "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
    "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "thirty" to 30,
    "jeden" to 1, "jedna" to 1, "jedno" to 1, "dwa" to 2, "dwie" to 2, "trzy" to 3, "cztery" to 4,
    "piec" to 5, "szesc" to 6, "siedem" to 7, "osiem" to 8, "dziewiec" to 9, "dziesiec" to 10,
    "pietnascie" to 15, "trzydziesci" to 30,
)

private val PL_HOUR_WORDS: Map<String, Int> = mapOf(
    "pierwszej" to 1, "drugiej" to 2, "trzeciej" to 3, "czwartej" to 4, "piatej" to 5, "szostej" to 6,
    "siodmej" to 7, "osmej" to 8, "dziewiatej" to 9, "dziesiatej" to 10, "jedenastej" to 11,
    "dwunastej" to 12,
)

private val FIXED_OFFSETS: Map<String, (ZonedDateTime) -> ZonedDateTime> = mapOf(
    "pol godziny" to { it.plusMinutes(30) }, "half an hour" to { it.plusMinutes(30) },
    "godzine" to { it.plusHours(1) }, "an hour" to { it.plusHours(1) },
    "tydzien" to { it.plusWeeks(1) }, "a week" to { it.plusWeeks(1) },
)

private val PM_SUFFIXES: Set<String> = setOf("pm", "wieczorem", "po poludniu", "in the evening", "in the afternoon")

private data class Hit(val start: Int, val end: Int)

private data class DateHit(val date: LocalDate, val hit: Hit, val implicitToday: Boolean)

private data class TimeHit(val time: LocalTime, val hit: Hit)

object VoiceCaptureDates {
    private val DEFAULT_TIME: LocalTime = LocalTime.of(9, 0)

    /** Parses the first date/time expression in [text], or null when there is none. */
    fun parse(text: String, now: ZonedDateTime): CaptureWhen? {
        val folded = foldCaptureText(text)
        val relative = relativeOffset(folded, text, now)
        if (relative != null) return relative
        val time = timeOfDay(folded)
        val date = dayWord(folded, now) ?: weekday(folded, now, time) ?: explicitDate(folded, now)
        return combine(text, now, date, time)
    }

    private fun combine(
        text: String,
        now: ZonedDateTime,
        date: DateHit?,
        time: TimeHit?,
    ): CaptureWhen? {
        if (date == null && time == null) return null
        val parts = listOfNotNull(date?.hit, time?.hit).map { text.substring(it.start, it.end).trim() }
        var day = date?.date ?: now.toLocalDate()
        val clock = time?.time ?: DEFAULT_TIME
        if (date == null && time != null && !clock.isAfter(now.toLocalTime())) {
            day = day.plusDays(1)
        }
        var moment = ZonedDateTime.of(day, clock, now.zone)
        if (date?.implicitToday == true && time != null && !moment.isAfter(now)) {
            moment = moment.plusDays(1)
        }
        return CaptureWhen(moment, time != null, parts)
    }

    /** "za dwie godziny", "in 30 minutes", "za tydzień", "in a week", "za pół godziny". */
    private fun relativeOffset(folded: String, text: String, now: ZonedDateTime): CaptureWhen? {
        val pattern = Regex(
            """\b(?:za|in)\s+(pol godziny|half an hour|godzine|an hour|tydzien|a week""" +
                """|(\d+|[a-z]+)\s+(minut\w*|minutes?|mins?|godzin\w*|hours?|hrs?|dni|days?|tygodni\w*|weeks?))\b""",
        )
        val match = pattern.find(folded)
        val moment = match?.let { relativeMoment(now, it) }
        return if (match == null || moment == null) {
            null
        } else {
            CaptureWhen(moment, true, listOf(text.substring(match.range.first, match.range.last + 1)))
        }
    }

    private fun dayWord(folded: String, now: ZonedDateTime): DateHit? {
        val pattern = Regex("""\b(dzisiaj|dzis|today|pojutrze|day after tomorrow|jutro|tomorrow)\b""")
        val match = pattern.find(folded) ?: return null
        val offset = when (match.groupValues[1]) {
            "dzisiaj", "dzis", "today" -> 0L
            "pojutrze", "day after tomorrow" -> 2L
            else -> 1L
        }
        return DateHit(
            now.toLocalDate().plusDays(offset),
            Hit(match.range.first, match.range.last + 1),
            implicitToday = offset == 0L,
        )
    }

    private fun weekday(folded: String, now: ZonedDateTime, time: TimeHit?): DateHit? {
        val names = WEEKDAYS.keys.joinToString("|")
        val nextMatch = Regex("""\b(?:w\s+)?(?:przyszl\w+|next)\s+($names)\b""").find(folded)
        val plainMatch = Regex("""\b(?:w|on)\s+($names)\b|\b($names)\s+at\b""").find(folded)
        val today = now.toLocalDate()
        return when {
            nextMatch != null -> {
                val target = WEEKDAYS.getValue(nextMatch.groupValues[1])
                var toNextMonday = (8 - today.dayOfWeek.value) % 7
                if (toNextMonday == 0) toNextMonday = 7
                val date = today.plusDays((toNextMonday + target.value - 1).toLong())
                DateHit(date, Hit(nextMatch.range.first, nextMatch.range.last + 1), false)
            }
            plainMatch != null -> {
                val name = plainMatch.groupValues[1].ifEmpty { plainMatch.groupValues[2] }
                val target = WEEKDAYS.getValue(name)
                var offset = (target.value - today.dayOfWeek.value + 7) % 7
                if (offset == 0 && time != null && !time.time.isAfter(now.toLocalTime())) offset = 7
                DateHit(
                    today.plusDays(offset.toLong()),
                    Hit(plainMatch.range.first, plainMatch.range.last + 1),
                    implicitToday = offset == 0,
                )
            }
            else -> null
        }
    }

    private fun explicitDate(folded: String, now: ZonedDateTime): DateHit? {
        val months = MONTHS.keys.joinToString("|")
        val dayMonth = Regex("""\b(\d{1,2})\s+($months)(?:\s+(\d{4}))?\b""").find(folded)
        val monthDay = Regex("""\b($months)\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?\b""").find(folded)
        val dotted = Regex("""\b(\d{1,2})\.(\d{1,2})(?:\.(\d{4}))?\b""").find(folded)
        val parsed = when {
            dayMonth != null -> Triple(
                dayMonth.groupValues[1].toInt(),
                MONTHS.getValue(dayMonth.groupValues[2]),
                dayMonth.groupValues[3],
            ) to dayMonth
            monthDay != null -> Triple(
                monthDay.groupValues[2].toInt(),
                MONTHS.getValue(monthDay.groupValues[1]),
                monthDay.groupValues[3],
            ) to monthDay
            dotted != null && dotted.groupValues[2].toInt() in 1..12 -> Triple(
                dotted.groupValues[1].toInt(),
                dotted.groupValues[2].toInt(),
                dotted.groupValues[3],
            ) to dotted
            else -> null
        }
        val date = parsed?.let { resolveExplicitDate(it.first, now) }
        return if (parsed == null || date == null) {
            null
        } else {
            DateHit(date, Hit(parsed.second.range.first, parsed.second.range.last + 1), false)
        }
    }

    private fun resolveExplicitDate(parts: Triple<Int, Int, String>, now: ZonedDateTime): LocalDate? {
        val (day, month, yearText) = parts
        return runCatching {
            val year = yearText.toIntOrNull() ?: now.year
            var candidate = LocalDate.of(year, month, day)
            if (yearText.isEmpty() && candidate.isBefore(now.toLocalDate())) {
                candidate = candidate.plusYears(1)
            }
            candidate
        }.getOrNull()
    }

    private fun timeOfDay(folded: String): TimeHit? = wordTime(folded) ?: numericTime(folded)

    private fun wordTime(folded: String): TimeHit? {
        val wordHours = PL_HOUR_WORDS.keys.joinToString("|")
        val match = Regex("""\b(?:o\s+($wordHours|polnocy)|(?:o|w)\s+(poludnie))\b""").find(folded)
        return match?.let {
            val hour = when {
                it.groupValues[2] == "poludnie" -> 12
                it.groupValues[1] == "polnocy" -> 0
                else -> PL_HOUR_WORDS.getValue(it.groupValues[1])
            }
            TimeHit(LocalTime.of(hour, 0), Hit(it.range.first, it.range.last + 1))
        }
    }

    private fun numericTime(folded: String): TimeHit? {
        val pattern = Regex(
            """\b(?:o(?:\s+godzinie)?|at|na\s+godzine)\s+(\d{1,2})(?:[:.](\d{2}))?(?:\s?""" +
                """(am|pm|rano|wieczorem|po poludniu|w nocy|in the evening|in the afternoon|in the morning))?\b""" +
                """|\b(\d{1,2}):(\d{2})\s*(am|pm)?\b""",
        )
        val match = pattern.find(folded)
        val hourRaw = match?.groupValues?.get(1)?.ifEmpty { match.groupValues[4] }?.toIntOrNull()
        val minuteRaw = match?.groupValues?.get(2)?.ifEmpty { match.groupValues[5] }.orEmpty()
        val suffix = match?.groupValues?.get(3)?.ifEmpty { match.groupValues[6] }.orEmpty()
        val minute = if (minuteRaw.isEmpty()) 0 else minuteRaw.toInt()
        val valid = match != null && hourRaw != null && hourRaw <= 23 && minute <= 59
        return if (!valid || match == null || hourRaw == null) {
            null
        } else {
            TimeHit(
                LocalTime.of(adjustHour(hourRaw, suffix), minute),
                Hit(match.range.first, match.range.last + 1),
            )
        }
    }
}

/** Lowercases and folds Polish diacritics 1:1, so match indices map to the original. */
internal fun foldCaptureText(text: String): String {
    val folded = StringBuilder(text.length)
    for (ch in text.lowercase()) {
        folded.append(
            when (ch) {
                'ą' -> 'a'
                'ć' -> 'c'
                'ę' -> 'e'
                'ł' -> 'l'
                'ń' -> 'n'
                'ó' -> 'o'
                'ś' -> 's'
                'ź', 'ż' -> 'z'
                else -> ch
            },
        )
    }
    return folded.toString()
}

private fun relativeMoment(now: ZonedDateTime, match: MatchResult): ZonedDateTime? {
    val fixed = FIXED_OFFSETS[match.groupValues[1]]
    val amount = match.groupValues[2].toLongOrNull() ?: WORD_NUMBERS[match.groupValues[2]]
    return when {
        fixed != null -> fixed(now)
        amount == null -> null
        else -> unitMoment(now, amount, match.groupValues[3])
    }
}

private fun unitMoment(now: ZonedDateTime, amount: Long, unit: String): ZonedDateTime =
    when {
        unit.startsWith("min") -> now.plusMinutes(amount)
        unit.startsWith("godzin") || unit.startsWith("hour") || unit.startsWith("hr") ->
            now.plusHours(amount)
        unit == "dni" || unit.startsWith("day") -> now.plusDays(amount)
        else -> now.plusWeeks(amount)
    }

private fun adjustHour(hour: Int, suffix: String): Int =
    when {
        suffix in PM_SUFFIXES && hour < 12 -> hour + 12
        suffix == "am" && hour == 12 -> 0
        else -> hour
    }
