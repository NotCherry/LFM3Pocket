package com.notcherry.lfm3pocket

import java.time.LocalDate
import java.time.ZoneId

/**
 * Everything the note flow needs before the approval card (issue #583 PR4):
 * the ROI that was (or will be) detail-read, the parsed transcription, the
 * Mirage-vs-transcription cross-check, and the Markdown draft with `[?]`
 * marks where the two readers disagree. Building this never executes a
 * tool: the caller still proposes `note_create` tainted with Source.IMAGE
 * onto the existing Approve/Reject card.
 */
data class DetailNotePrep(
    val roi: PixelRect?,
    val transcription: NoteTranscription,
    val crossCheck: MirageOcrCrossCheck.Result,
    /** Markdown draft, disagreement lines already marked `[?]`. */
    val markdown: String,
) {
    val title: String get() = transcription.noteTitle("Camera note")

    /**
     * Epoch seconds for a reminder/calendar follow-up from the first
     * extracted date (its own time, else 09:00 local), or null.
     */
    fun startEpochSec(zone: ZoneId = ZoneId.systemDefault()): Long? {
        val first = transcription.dates.firstOrNull() ?: return null
        val time = first.time ?: java.time.LocalTime.of(9, 0)
        return first.date.atTime(time).atZone(zone).toEpochSecond()
    }
}

object MirageDetailNoteFlow {

    /**
     * Assembles a [DetailNotePrep] from a detail transcription (Omni crop
     * reading) cross-checked against Mirage OCR lines. When no detail
     * reading exists yet, pass the OCR lines as [transcriptionRaw] plain
     * text: the draft is then the OCR itself, the cross-check trivially
     * agrees, and [DetailNotePrep.roi] still names the crop a detail pass
     * should read — the caller must not present that as verified.
     */
    @Suppress("LongParameterList") // Record + frame + reading + clock mirror the flow.
    fun prepare(
        record: MirageRecord?,
        frameWidth: Int,
        frameHeight: Int,
        transcriptionRaw: String?,
        mirageOcrLines: List<String>,
        reference: LocalDate? = null,
    ): DetailNotePrep? {
        val parsed = NoteTranscriptionParser.parse(transcriptionRaw, reference)
        val transcription = (parsed as? NoteTranscriptionResult.Success)
            ?.transcription ?: return null
        val crossCheck = MirageOcrCrossCheck.compare(
            transcription.lines,
            mirageOcrLines,
        )
        val annotated = MirageOcrCrossCheck.annotateUncertain(
            transcription.lines,
            mirageOcrLines,
        )
        return DetailNotePrep(
            roi = record?.let { MirageRoi.detailRoi(it, frameWidth, frameHeight) },
            transcription = transcription,
            crossCheck = crossCheck,
            markdown = transcription.toMarkdown(annotated),
        )
    }
}
