package com.notcherry.lfm3pocket

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #583 PR4: deterministic date extraction, PL + EN. */
class MirageDateExtractionTest {
    // 2026-12-21 is a Monday.
    private val reference: LocalDate = LocalDate.of(2026, 12, 21)

    @Test
    fun isoAndDottedWithTrailingTime() {
        val dates = MirageDateExtraction.extract(
            listOf("Spotkanie 12.05.2027 o 18:30", "deadline 2027-06-01 09:15"),
        )
        assertEquals(2, dates.size)
        assertEquals(LocalDate.of(2027, 5, 12), dates[0].date)
        assertEquals(LocalTime.of(18, 30), dates[0].time)
        assertEquals("12.05.2027 o 18:30", dates[0].raw)
        assertEquals(LocalDate.of(2027, 6, 1), dates[1].date)
        assertEquals(LocalTime.of(9, 15), dates[1].time)
    }

    @Test
    fun polishAndEnglishMonthNames() {
        val dates = MirageDateExtraction.extract(
            listOf(
                "Koncert 12 maja 2027",
                "May 20, 2027 at 6:30",
                "3 September 2027",
            ),
        )
        assertEquals(
            listOf(
                LocalDate.of(2027, 5, 12),
                LocalDate.of(2027, 5, 20),
                LocalDate.of(2027, 9, 3),
            ),
            dates.map { it.date },
        )
        assertEquals(LocalTime.of(6, 30), dates[1].time)
    }

    @Test
    fun invalidCalendarDatesAreRejectedNotRolled() {
        assertTrue(
            MirageDateExtraction.extract(listOf("31.02.2027", "2027-13-01")).isEmpty(),
        )
        val invalidTime = MirageDateExtraction.extract(listOf("12.05.2027 25:00"))
        assertEquals(1, invalidTime.size)
        assertNull(invalidTime[0].time)
    }

    @Test
    fun slashDatesAreDayFirstAndFlaggedWhenAmbiguous() {
        val ambiguous = MirageDateExtraction.extract(listOf("05/12/2027"))
        assertEquals(LocalDate.of(2027, 12, 5), ambiguous[0].date)
        assertTrue(ambiguous[0].ambiguous)

        val clear = MirageDateExtraction.extract(listOf("13/12/2027"))
        assertEquals(LocalDate.of(2027, 12, 13), clear[0].date)
        assertFalse(clear[0].ambiguous)
    }

    @Test
    fun yearlessAndRelativeNeedReference() {
        assertTrue(MirageDateExtraction.extract(listOf("12.05.", "jutro")).isEmpty())

        val dates = MirageDateExtraction.extract(
            listOf("Urodziny 12.05.", "Oddać jutro o 9:00", "12 maja"),
            reference,
        )
        // 12.05. and 12 maja dedupe to one date; both roll to 2027.
        assertEquals(2, dates.size)
        assertEquals(LocalDate.of(2027, 5, 12), dates[0].date)
        assertTrue(dates[0].inferredYear)
        assertEquals(LocalDate.of(2026, 12, 22), dates[1].date)
        assertEquals(LocalTime.of(9, 0), dates[1].time)
    }

    @Test
    fun weekdayResolvesToNextOccurrenceFlaggedAmbiguous() {
        val friday = MirageDateExtraction.extract(listOf("w piątek 18:00"), reference)
        assertEquals(LocalDate.of(2026, 12, 25), friday[0].date)
        assertEquals(LocalTime.of(18, 0), friday[0].time)
        assertTrue(friday[0].ambiguous)

        val monday = MirageDateExtraction.extract(listOf("on Monday"), reference)
        assertEquals(reference, monday[0].date)
    }

    @Test
    fun documentOrderAndDedupe() {
        val dates = MirageDateExtraction.extract(
            listOf("2027-12-01", "12.05.2027", "powtórka 2027-05-12"),
        )
        assertEquals(
            listOf(LocalDate.of(2027, 12, 1), LocalDate.of(2027, 5, 12)),
            dates.map { it.date },
        )
        assertEquals(1, dates[1].lineIndex)
    }

    @Test
    fun bareFractionIsFlaggedAmbiguous() {
        val dates = MirageDateExtraction.extract(listOf("1/2 szklanki"), reference)
        assertEquals(1, dates.size)
        assertTrue(dates[0].ambiguous)
        assertTrue(dates[0].inferredYear)
    }
}
