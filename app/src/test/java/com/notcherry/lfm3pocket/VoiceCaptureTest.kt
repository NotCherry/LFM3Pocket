package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Voice capture classifier corpus (spec §2 acceptance): ≥30 PL and ≥30 EN
 * sentences, ≥90% classified confidently and correctly, and every remaining
 * sentence must land in the user choice with the expected kind among the
 * options — never a confident wrong guess. Fixed now = Thu 2026-12-17 10:00.
 */
class VoiceCaptureTest {
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 17, 10, 0, 0, 0, ZoneId.of("Europe/Warsaw"))

    private data class Case(val text: String, val expected: CaptureKind)

    private val polish = listOf(
        Case("Zapisz notatkę: hasło do wifi jest na lodówce", CaptureKind.NOTE),
        Case("Zanotuj pomysł na prezent dla mamy", CaptureKind.NOTE),
        Case("Kup mleko, chleb i jajka", CaptureKind.NOTE),
        Case("Pomysł: aplikacja do śledzenia nawodnienia", CaptureKind.NOTE),
        Case("Notatka z rozmowy: klient chce rabat 10 procent", CaptureKind.NOTE),
        Case("Zapisz przepis na sernik od babci", CaptureKind.NOTE),
        Case("Lista zakupów: kawa, herbata, cukier", CaptureKind.NOTE),
        Case("Dzisiaj w pracy było ciężko, szef zmienił priorytety", CaptureKind.NOTE),
        Case("Zapamiętaj, że Anna lubi kawę bez cukru", CaptureKind.NOTE),
        Case("Cytat: prostota jest szczytem wyrafinowania", CaptureKind.NOTE),
        Case("Zapisz, że numer do hydraulika to 600 100 200", CaptureKind.NOTE),
        Case("Książki do przeczytania: Diuna i Solaris", CaptureKind.NOTE),
        Case("Spotkanie z Anną jutro o 15:30", CaptureKind.EVENT),
        Case("Wizyta u dentysty w piątek o 9", CaptureKind.EVENT),
        Case("Umów spotkanie zespołu w przyszły poniedziałek o 10", CaptureKind.EVENT),
        Case("Obiad z rodzicami w niedzielę o 13", CaptureKind.EVENT),
        Case("Trening jutro o 18", CaptureKind.EVENT),
        Case("Egzamin z matematyki 20 grudnia o 11", CaptureKind.EVENT),
        Case("Lot do Krakowa pojutrze o 6:45", CaptureKind.EVENT),
        Case("Rozmowa kwalifikacyjna w środę o 12", CaptureKind.EVENT),
        Case("Urodziny mamy 5 stycznia", CaptureKind.EVENT),
        Case("Zajęcia z angielskiego dziś o 17", CaptureKind.EVENT),
        Case("Kolacja z Markiem jutro o 19", CaptureKind.EVENT),
        Case("Spotkanie", CaptureKind.EVENT),
        Case("Przypomnij mi jutro o 9, żeby zadzwonić do mamy", CaptureKind.REMINDER),
        Case("Przypomnij za godzinę o lekach", CaptureKind.REMINDER),
        Case("Nie zapomnij kupić biletu jutro rano", CaptureKind.REMINDER),
        Case("Przypomnienie: wysłać fakturę w piątek o 12", CaptureKind.REMINDER),
        Case("Jutro o 8 zadzwonić do lekarza", CaptureKind.REMINDER),
        Case("Za 30 minut wyjść z domu", CaptureKind.REMINDER),
        Case("Przypomnij mi w przyszły piątek o przeglądzie auta", CaptureKind.REMINDER),
        Case("O 17 wysłać raport do szefa", CaptureKind.REMINDER),
        Case("Nie zapomnij o spotkaniu jutro o 10", CaptureKind.REMINDER),
        Case("Kupić chleb jutro", CaptureKind.REMINDER),
        Case("Zadzwonić do mamy", CaptureKind.REMINDER),
        Case("Spotkanie z Anną i przypomnij mi o nim jutro", CaptureKind.EVENT),
        Case("Zapisz adres: ulica Długa 5, Gdańsk", CaptureKind.NOTE),
        Case("Pomysł na weekend: rower nad morze", CaptureKind.NOTE),
        Case("Koncert w sobotę o 20", CaptureKind.EVENT),
        Case("Śniadanie z Kasią jutro o 8", CaptureKind.EVENT),
        Case("Przypomnij mi pojutrze o 7 o treningu", CaptureKind.REMINDER),
        Case("Za 15 minut zadzwonić do biura", CaptureKind.REMINDER),
    )

    private val english = listOf(
        Case("Note: wifi password is on the fridge", CaptureKind.NOTE),
        Case("Write down an idea for mom's gift", CaptureKind.NOTE),
        Case("Buy milk, bread and eggs", CaptureKind.NOTE),
        Case("Idea: an app for tracking hydration", CaptureKind.NOTE),
        Case("Meeting notes: the client wants a 10 percent discount", CaptureKind.NOTE),
        Case("Save grandma's cheesecake recipe", CaptureKind.NOTE),
        Case("Shopping list: coffee, tea, sugar", CaptureKind.NOTE),
        Case("Today at work was rough, my boss changed priorities", CaptureKind.NOTE),
        Case("Remember that Anna likes coffee without sugar", CaptureKind.NOTE),
        Case("Quote: simplicity is the ultimate sophistication", CaptureKind.NOTE),
        Case("Save the plumber's number 600 100 200", CaptureKind.NOTE),
        Case("Books to read: Dune and Solaris", CaptureKind.NOTE),
        Case("Meeting with Anna tomorrow at 3:30pm", CaptureKind.EVENT),
        Case("Dentist appointment on Friday at 9", CaptureKind.EVENT),
        Case("Schedule a team meeting next Monday at 10", CaptureKind.EVENT),
        Case("Lunch with parents on Sunday at 1pm", CaptureKind.EVENT),
        Case("Training tomorrow at 6pm", CaptureKind.EVENT),
        Case("Math exam on December 20 at 11", CaptureKind.EVENT),
        Case("Flight to Krakow the day after tomorrow at 6:45", CaptureKind.EVENT),
        Case("Job interview on Wednesday at 12", CaptureKind.EVENT),
        Case("Mom's birthday on January 5", CaptureKind.EVENT),
        Case("English lesson today at 5pm", CaptureKind.EVENT),
        Case("Dinner with Mark tomorrow at 7pm", CaptureKind.EVENT),
        Case("Meeting", CaptureKind.EVENT),
        Case("Remind me tomorrow at 9 to call mom", CaptureKind.REMINDER),
        Case("Remind me in an hour about the medicine", CaptureKind.REMINDER),
        Case("Don't forget to buy the ticket tomorrow", CaptureKind.REMINDER),
        Case("Reminder: send the invoice on Friday at 12", CaptureKind.REMINDER),
        Case("Tomorrow at 8 call the doctor", CaptureKind.REMINDER),
        Case("In 30 minutes leave the house", CaptureKind.REMINDER),
        Case("Remind me next Friday about the car inspection", CaptureKind.REMINDER),
        Case("At 5pm send the report to my boss", CaptureKind.REMINDER),
        Case("Don't forget the meeting tomorrow at 10", CaptureKind.REMINDER),
        Case("Buy bread tomorrow", CaptureKind.REMINDER),
        Case("Call mom", CaptureKind.REMINDER),
        Case("Meeting with Anna, remind me about it tomorrow", CaptureKind.EVENT),
        Case("Note: the spare key is under the mat", CaptureKind.NOTE),
        Case("Idea for the weekend: bike to the sea", CaptureKind.NOTE),
        Case("Concert on Saturday at 8pm", CaptureKind.EVENT),
        Case("Breakfast with Kate tomorrow at 8", CaptureKind.EVENT),
        Case("Remind me the day after tomorrow at 7 about training", CaptureKind.REMINDER),
        Case("In 15 minutes call the office", CaptureKind.REMINDER),
    )

    private fun assertCorpus(name: String, cases: List<Case>) {
        assertTrue("$name corpus too small: ${cases.size}", cases.size >= 30)
        var confidentCorrect = 0
        for (case in cases) {
            val result = VoiceCapture.classify(case.text, now)
            if (result.needsChoice) {
                assertTrue(
                    "$name choice must offer ${case.expected}: ${case.text} -> ${result.options}",
                    case.expected in result.options,
                )
                assertTrue("$name choice options 2-3: ${case.text}", result.options.size in 2..3)
            } else {
                assertEquals("$name confident kind: ${case.text}", case.expected, result.proposal.kind)
                confidentCorrect++
            }
        }
        val accuracy = confidentCorrect.toDouble() / cases.size
        assertTrue("$name accuracy $confidentCorrect/${cases.size} below 90%", accuracy >= 0.90)
    }

    @Test
    fun polishCorpus() = assertCorpus("PL", polish)

    @Test
    fun englishCorpus() = assertCorpus("EN", english)

    @Test
    fun proposalExtractsTitleTagsAndWhen() {
        val reminder = VoiceCapture.classify("Przypomnij mi jutro o 9, żeby zadzwonić do mamy", now)
        assertEquals("Zadzwonić do mamy", reminder.proposal.title)
        assertEquals("2026-12-18T09:00", reminder.proposal.scheduledAt?.dateTime?.toLocalDateTime().toString())
        assertEquals("set_reminder", reminder.proposal.toolName)

        val note = VoiceCapture.classify("Zapisz notatkę: kupić kawę #zakupy", now)
        assertEquals(CaptureKind.NOTE, note.proposal.kind)
        assertTrue("zakupy" in note.proposal.tags)
        assertEquals("note_create", note.proposal.toolName)
        assertEquals(note.proposal.title, note.proposal.toolArguments()["title"])

        val event = VoiceCapture.classify("Urodziny mamy 5 stycznia", now)
        assertEquals("create_event", event.proposal.toolName)
        assertEquals("true", event.proposal.toolArguments()["all_day"])
    }

    @Test
    fun reminderWithoutWhenGetsVisibleDefault() {
        val result = VoiceCapture.classify("Przypomnij mi o lekach", now)
        assertEquals(CaptureKind.REMINDER, result.proposal.kind)
        assertTrue(result.proposal.whenIsDefault)
        assertEquals("2026-12-18T09:00", result.proposal.scheduledAt?.dateTime?.toLocalDateTime().toString())
    }
}
