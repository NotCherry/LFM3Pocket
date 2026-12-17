package com.notcherry.lfm3pocket

import java.time.ZonedDateTime

/**
 * Voice capture intent classification (spec §2): transcript → vault note,
 * calendar event, or reminder. Deterministic keyword scoring in PL/EN — the
 * model is not involved, so capture works offline and without a loaded model.
 *
 * Confidence policy: an explicit verb ("przypomnij", "remind me", "zanotuj")
 * or an event noun with a date is confident. Competing signals, an event
 * with no date, or a bare action ("Call mom") return
 * [CaptureResult.needsChoice] with 2–3 options for the user instead of a
 * guess. A transcript with no actionable signal files as a note: the vault
 * is the safe, reversible sink. Nothing here writes anything; the proposal
 * only becomes a tool call after the Approve card (FP-8.2).
 */
enum class CaptureKind { NOTE, EVENT, REMINDER }

data class CaptureProposal(
    val kind: CaptureKind,
    val title: String,
    val body: String,
    val tags: List<String>,
    val scheduledAt: CaptureWhen?,
    /** True when [scheduledAt] is a suggested default (tomorrow 09:00), not spoken. */
    val whenIsDefault: Boolean,
) {
    /** Existing guarded tool that performs this capture after Approve. */
    val toolName: String
        get() = when (kind) {
            CaptureKind.NOTE -> "note_create"
            CaptureKind.EVENT -> "create_event"
            CaptureKind.REMINDER -> "set_reminder"
        }

    fun toolArguments(): Map<String, String> =
        when (kind) {
            CaptureKind.NOTE -> mapOf(
                "title" to title, "content" to body, "folder" to "",
                "tags" to tags.joinToString(","),
            )
            CaptureKind.EVENT -> eventArguments()
            CaptureKind.REMINDER -> mapOf(
                "when_epoch_sec" to epochSec().toString(), "title" to title, "body" to body,
            )
        }

    private fun epochSec(): Long = (scheduledAt?.dateTime ?: ZonedDateTime.now()).toEpochSecond()

    private fun eventArguments(): Map<String, String> {
        val start = scheduledAt?.dateTime ?: ZonedDateTime.now()
        val allDay = scheduledAt?.hasTime != true
        val end = if (allDay) start.plusDays(1) else start.plusHours(1)
        return mapOf(
            "title" to title, "start_epoch_sec" to start.toEpochSecond().toString(),
            "end_epoch_sec" to end.toEpochSecond().toString(), "calendar_id" to "",
            "all_day" to allDay.toString(), "location" to "", "notes" to body,
        )
    }
}

data class CaptureResult(
    val proposal: CaptureProposal,
    val needsChoice: Boolean,
    /** Kinds offered to the user when [needsChoice]; proposal.kind is first. */
    val options: List<CaptureKind>,
)

object VoiceCapture {
    fun classify(transcript: String, now: ZonedDateTime): CaptureResult {
        val text = transcript.trim()
        val folded = foldCaptureText(text)
        val whenParsed = VoiceCaptureDates.parse(text, now)
        val scores = score(folded, whenParsed)
        val ranked = CaptureKind.entries.sortedByDescending { scores[it] ?: 0 }
        val top = ranked[0]
        val margin = (scores[top] ?: 0) - (scores[ranked[1]] ?: 0)
        val competing = margin < 2 && (top != CaptureKind.NOTE || (scores[ranked[1]] ?: 0) >= 2)
        val needsChoice = competing || (top == CaptureKind.EVENT && whenParsed == null)
        val options = if (needsChoice) ranked.take(3) else listOf(top)
        return CaptureResult(proposal(top, text, folded, whenParsed, now), needsChoice, options)
    }

    /** Rebuilds the proposal for a kind the user picked on the card. */
    fun proposalFor(kind: CaptureKind, transcript: String, now: ZonedDateTime): CaptureProposal {
        val text = transcript.trim()
        return proposal(kind, text, foldCaptureText(text), VoiceCaptureDates.parse(text, now), now)
    }

    private fun proposal(
        kind: CaptureKind,
        text: String,
        folded: String,
        whenParsed: CaptureWhen?,
        now: ZonedDateTime,
    ): CaptureProposal {
        val needsWhen = kind != CaptureKind.NOTE && whenParsed == null
        val effectiveWhen = whenParsed ?: if (needsWhen) {
            CaptureWhen(now.plusDays(1).withHour(9).withMinute(0).withSecond(0), false, emptyList())
        } else {
            null
        }
        return CaptureProposal(
            kind = kind,
            title = captureTitle(text, whenParsed),
            body = text,
            tags = captureTags(text, folded),
            scheduledAt = effectiveWhen,
            whenIsDefault = needsWhen,
        )
    }

    private fun score(folded: String, whenParsed: CaptureWhen?): Map<CaptureKind, Int> {
        val scores = mutableMapOf(CaptureKind.NOTE to 1, CaptureKind.EVENT to 0, CaptureKind.REMINDER to 0)
        fun add(kind: CaptureKind, points: Int) {
            scores[kind] = (scores[kind] ?: 0) + points
        }
        val reminderAt = firstIndex(folded, REMINDER_PHRASES)
        val eventAt = firstIndex(folded, EVENT_PHRASES)
        if (reminderAt >= 0) add(CaptureKind.REMINDER, 3)
        if (firstIndex(folded, NOTE_PHRASES) >= 0) add(CaptureKind.NOTE, 3)
        if (eventAt >= 0) add(CaptureKind.EVENT, if (whenParsed != null) 4 else 2)
        // "Nie zapomnij o spotkaniu" is a reminder about an event; an event
        // mentioned before the reminder verb is two competing intents.
        if (reminderAt >= 0 && eventAt > reminderAt) add(CaptureKind.EVENT, -3)
        scoreAction(folded, whenParsed, ::add)
        return scores
    }

    private fun scoreAction(
        folded: String,
        whenParsed: CaptureWhen?,
        add: (CaptureKind, Int) -> Unit,
    ) {
        val action = firstIndex(folded, ACTION_PHRASES) >= 0
        val shopping = firstIndex(folded, SHOPPING_PHRASES) >= 0
        val timedPoints = when {
            whenParsed?.hasTime == true -> 3
            whenParsed != null -> 2
            else -> 0
        }
        when {
            action && timedPoints > 0 -> add(CaptureKind.REMINDER, timedPoints)
            action && !shopping -> add(CaptureKind.REMINDER, 2)
            shopping && timedPoints > 0 -> add(CaptureKind.REMINDER, timedPoints)
            shopping -> add(CaptureKind.NOTE, 2)
        }
        // "Za 30 minut wyjść" / "in 30 minutes leave": a relative offset with
        // no event noun is a reminder even without a known action verb.
        if (whenParsed != null && isRelative(folded) && firstIndex(folded, EVENT_PHRASES) < 0) {
            add(CaptureKind.REMINDER, 2)
        }
    }

    private fun isRelative(folded: String): Boolean =
        Regex("""\b(za|in)\s+(\d+|[a-z]+)\s+(minut|minutes?|godzin|hours?|dni|days?)\b""")
            .containsMatchIn(folded) ||
            folded.contains("za godzine") || folded.contains("in an hour") ||
            folded.contains("pol godziny") || folded.contains("half an hour")
}

private fun firstIndex(folded: String, phrases: List<String>): Int =
    phrases.map { phrase ->
        Regex("""\b${Regex.escape(phrase)}""").find(folded)?.range?.first ?: -1
    }.filter { it >= 0 }.minOrNull() ?: -1

private val REMINDER_PHRASES = listOf(
    "przypomnij", "przypomnienie", "nie zapomnij", "remind me", "reminder",
    "don't forget", "do not forget", "dont forget",
)

private val NOTE_PHRASES = listOf(
    "notatka", "notatki", "zanotuj", "zapisz", "note:", "notes:", "meeting notes",
    "write down", "lista zakupow", "shopping list", "pomysl", "idea", "przepis",
    "recipe", "cytat", "quote", "zapamietaj, ze", "zapamietaj ze", "remember that",
    "ksiazki do przeczytania", "books to read", "save the", "save grandma",
)

private val EVENT_PHRASES = listOf(
    "spotkanie", "meeting", "wizyta", "appointment", "obiad", "lunch", "kolacja",
    "dinner", "trening", "training", "egzamin", "exam", "lot do", "flight",
    "rozmowa kwalifikacyjna", "interview", "urodziny", "birthday", "zajecia",
    "lesson", "umow", "schedule", "dentyst", "dentist", "sniadanie", "breakfast with",
    "koncert", "concert", "wyjazd", "trip to",
)

private val ACTION_PHRASES = listOf(
    "zadzwonic", "zadzwon", "wyslac", "wyslij", "wyjsc", "odebrac", "zaplacic",
    "zamowic", "call", "send", "leave", "pick up", "pay", "book",
)

private val SHOPPING_PHRASES = listOf("kupic", "kup", "buy")

private val TAG_TOPICS: List<Pair<String, List<String>>> = listOf(
    "zakupy" to listOf("kup", "buy", "lista zakupow", "shopping"),
    "praca" to listOf("praca", "pracy", "work", "szef", "boss", "klient", "client", "faktur", "invoice"),
    "zdrowie" to listOf("dentyst", "dentist", "lekarz", "doctor", "leki", "medicine", "apteka"),
    "pomysl" to listOf("pomysl", "idea"),
)

private fun captureTags(text: String, folded: String): List<String> {
    val hashtags = Regex("""#([\p{L}\p{N}_-]+)""").findAll(text).map { it.groupValues[1] }
    val topics = TAG_TOPICS.filter { (_, words) -> firstIndex(folded, words) >= 0 }.map { it.first }
    return (hashtags + topics).distinct().take(3).toList()
}

private val TITLE_TRIGGERS = listOf(
    Regex(
        """^(przypomnij mi|przypomnij|nie zapomnij|remind me|don't forget|do not forget)""" +
            """\s*,?\s*(o|to|about|żeby|aby)?\s*""",
        RegexOption.IGNORE_CASE,
    ),
    Regex("""^(zapisz notatkę|zapisz|zanotuj|notatka|note|write down|save)\s*:?\s*""", RegexOption.IGNORE_CASE),
    Regex("""^(przypomnienie|reminder)\s*:?\s*""", RegexOption.IGNORE_CASE),
)

private fun captureTitle(text: String, whenParsed: CaptureWhen?): String {
    var title = text
    for (part in whenParsed?.matchedParts.orEmpty()) {
        title = title.replace(part, " ", ignoreCase = true)
    }
    for (trigger in TITLE_TRIGGERS) {
        title = trigger.replace(title.trim(), "")
    }
    title = title.replace(Regex("""\s+"""), " ").trim(' ', ',', '.', ':', ';', '-')
    title = title.removePrefix("że ").removePrefix("that ")
    if (title.isEmpty()) title = text.take(60)
    val capped = if (title.length > 80) title.take(80).substringBeforeLast(' ') else title
    return capped.replaceFirstChar { it.uppercase() }
}
