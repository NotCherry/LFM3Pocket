package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Deterministic PL/EN date parsing for voice capture; fixed "now" = Thu 2026-12-17 10:00. */
class VoiceCaptureDatesTest {
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 17, 10, 0, 0, 0, ZoneId.of("Europe/Warsaw"))

    private fun parse(text: String): CaptureWhen? = VoiceCaptureDates.parse(text, now)

    private fun assertWhen(text: String, expected: String, hasTime: Boolean = true) {
        val parsed = parse(text)
        assertTrue("no date parsed from: $text", parsed != null)
        assertEquals(text, expected, parsed?.dateTime?.toLocalDateTime().toString())
        assertEquals(text, hasTime, parsed?.hasTime)
    }
    @Test
    fun polishDayWords() {
        assertWhen("spotkanie jutro o 15:30", "2026-12-18T15:30")
        assertWhen("zadzwonić pojutrze o 9", "2026-12-19T09:00")
        assertWhen("dziś o 18 kolacja", "2026-12-17T18:00")
        assertWhen("dzisiaj wieczorem", "2026-12-17T09:00", hasTime = false)
    }
    @Test
    fun englishDayWords() {
        assertWhen("meeting tomorrow at 3pm", "2026-12-18T15:00")
        assertWhen("call the day after tomorrow at 9:15", "2026-12-19T09:15")
        assertWhen("dentist today at 4:30 pm", "2026-12-17T16:30")
    }
    @Test
    fun plainWeekdayIsNearestOccurrence() {
        assertWhen("w piątek o 12 obiad", "2026-12-18T12:00")
        assertWhen("on Friday at 12 lunch", "2026-12-18T12:00")
        assertWhen("w poniedziałek o 8:30 standup", "2026-12-21T08:30")
        assertWhen("on Monday at 8:30 standup", "2026-12-21T08:30")
        // Same weekday as today, time still ahead: today. Time passed: next week.
        assertWhen("w czwartek o 18 trening", "2026-12-17T18:00")
        assertWhen("w czwartek o 8 trening", "2026-12-24T08:00")
    }
    @Test
    fun nextWeekdayIsNextCalendarWeek() {
        assertWhen("w przyszły piątek o 10", "2026-12-25T10:00")
        assertWhen("next Friday at 10", "2026-12-25T10:00")
        assertWhen("w przyszły poniedziałek", "2026-12-21T09:00", hasTime = false)
        assertWhen("next Monday at 9am", "2026-12-21T09:00")
    }
    @Test
    fun relativeOffsets() {
        assertWhen("przypomnij za godzinę", "2026-12-17T11:00")
        assertWhen("za dwie godziny zadzwonić", "2026-12-17T12:00")
        assertWhen("za 30 minut wyjść", "2026-12-17T10:30")
        assertWhen("za pół godziny", "2026-12-17T10:30")
        assertWhen("za 3 dni kontrola", "2026-12-20T10:00")
        assertWhen("remind me in an hour", "2026-12-17T11:00")
        assertWhen("in two hours call mom", "2026-12-17T12:00")
        assertWhen("in 45 minutes leave", "2026-12-17T10:45")
        assertWhen("in 3 days checkup", "2026-12-20T10:00")
        assertWhen("za tydzień przegląd", "2026-12-24T10:00")
        assertWhen("in a week review", "2026-12-24T10:00")
    }
    @Test
    fun explicitDates() {
        assertWhen("wizyta 20 grudnia o 11", "2026-12-20T11:00")
        assertWhen("appointment December 20 at 11", "2026-12-20T11:00")
        assertWhen("appointment 20 December at 11", "2026-12-20T11:00")
        assertWhen("urodziny 5 stycznia", "2027-01-05T09:00", hasTime = false)
        assertWhen("spotkanie 20.12 o 15", "2026-12-20T15:00")
        assertWhen("meeting 20.12.2026 at 15", "2026-12-20T15:00")
    }
    @Test
    fun clockTimes() {
        assertWhen("o 15:30 spotkanie", "2026-12-17T15:30")
        assertWhen("o godzinie 15 spotkanie", "2026-12-17T15:00")
        assertWhen("jutro o 9 rano", "2026-12-18T09:00")
        assertWhen("jutro o 7 wieczorem", "2026-12-18T19:00")
        assertWhen("tomorrow at 7 in the evening", "2026-12-18T19:00")
        assertWhen("tomorrow at 7pm", "2026-12-18T19:00")
        assertWhen("jutro o ósmej", "2026-12-18T08:00")
        assertWhen("jutro w południe", "2026-12-18T12:00")
        assertWhen("jutro o południe", "2026-12-18T12:00")
        assertWhen("at 12am tomorrow", "2026-12-18T00:00")
        // Bare time already past today rolls to tomorrow.
        assertWhen("o 8 zadzwonić", "2026-12-18T08:00")
        assertWhen("spotkanie 15:30", "2026-12-17T15:30")
    }
    @Test
    fun noDateReturnsNull() {
        assertNull(parse("kup mleko i chleb"))
        assertNull(parse("note: the wifi password is on the fridge"))
        assertNull(parse("pomysł na prezent dla mamy"))
        assertFalse(parse("wczoraj było spotkanie") != null)
    }
    @Test
    fun matchedPartsComeFromOriginalText() {
        val parsed = parse("Spotkanie jutro o 15:30 z Anną")
        assertEquals(listOf("jutro", "o 15:30"), parsed?.matchedParts)
        val weekday = parse("Obiad w przyszły piątek")
        assertEquals(listOf("w przyszły piątek"), weekday?.matchedParts)
    }
}
