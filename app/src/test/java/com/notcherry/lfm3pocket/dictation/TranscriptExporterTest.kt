package com.notcherry.lfm3pocket.dictation

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptExporterTest {

    private val turns = listOf(
        AlignedTurn("speaker_1", 0L, 4_250L, "Hello, world!"),
        AlignedTurn("speaker_2", 4_500L, 9_000L, "Quote \"test\" here", overlapSpeakerId = "speaker_1"),
    )
    private val names = mapOf("speaker_1" to "Anna", "speaker_2" to "Marek")

    @Test
    fun exportsValidSrtWithSpeakerAndOverlapTags() {
        val srt = TranscriptExporter.export("Sync", turns, names, ExportFormat.SRT)
        assertTrue(srt.contains("1\n00:00:00,000 --> 00:00:04,250\n[Anna] Hello, world!"))
        assertTrue(srt.contains("2\n00:00:04,500 --> 00:00:09,000\n[Marek + Anna] Quote \"test\" here"))
    }

    @Test
    fun exportsValidWebVttWithVoiceTags() {
        val vtt = TranscriptExporter.export("Sync", turns, names, ExportFormat.WEBVTT)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:04.250\n<v Anna>Hello, world!</v>"))
    }

    @Test
    fun exportsAudacityTabSeparatedLabels() {
        val txt = TranscriptExporter.export("Sync", turns, names, ExportFormat.AUDACITY_LABELS)
        val lines = txt.trim().lines()
        assertEquals(2, lines.size)
        assertEquals("0.000\t4.250\t[Anna] Hello, world!", lines[0])
    }

    @Test
    fun exportsEscapedCsvAndMarkdownAndJson() {
        val csv = TranscriptExporter.export("Sync", turns, names, ExportFormat.CSV)
        assertTrue(csv.startsWith("start_ms,end_ms,speaker,overlap_speaker,text\n"))
        assertTrue(csv.contains("\"Quote \"\"test\"\" here\""))

        val md = TranscriptExporter.export("Sync", turns, names, ExportFormat.MARKDOWN)
        assertTrue(md.startsWith("# Sync\n\n"))
        assertTrue(md.contains("- `[00:00]` **Anna**: Hello, world!"))

        val jsonStr = TranscriptExporter.export("Sync", turns, names, ExportFormat.JSON)
        val parsed = JSONObject(jsonStr)
        assertEquals("Sync", parsed.getString("title"))
        assertEquals(2, parsed.getJSONArray("turns").length())
        assertEquals("Anna", parsed.getJSONArray("turns").getJSONObject(0).getString("speaker"))
    }
}
