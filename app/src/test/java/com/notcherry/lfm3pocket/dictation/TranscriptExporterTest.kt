package com.notcherry.lfm3pocket.dictation

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun exportsValidWebVttWithEscapedVoiceTagsAndText() {
        val trickyTurns = listOf(
            AlignedTurn("speaker_1", 0L, 2_000L, "5 < 10 & 10 > 3"),
        )
        val trickyNames = mapOf("speaker_1" to "A<B>&C")
        val vtt = TranscriptExporter.export("Sync", trickyTurns, trickyNames, ExportFormat.WEBVTT)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("<v A&lt;B&gt;&amp;C>5 &lt; 10 &amp; 10 &gt; 3</v>"))
    }

    @Test
    fun exportsAudacityTabSeparatedLabels() {
        val txt = TranscriptExporter.export("Sync", turns, names, ExportFormat.AUDACITY_LABELS)
        val lines = txt.trim().lines()
        assertEquals(2, lines.size)
        assertEquals("0.000\t4.250\t[Anna] Hello, world!", lines[0])
    }

    @Test
    fun neutralizesCsvFormulaInjection() {
        val hostileTurns = listOf(
            AlignedTurn("s1", 0L, 1_000L, "=HYPERLINK(\"http://evil\")"),
            AlignedTurn("s2", 1_000L, 2_000L, "+1+2"),
            AlignedTurn("s3", 2_000L, 3_000L, "-cmd"),
            AlignedTurn("s4", 3_000L, 4_000L, "@SUM(A1:A2)"),
        )
        val hostileNames = mapOf("s1" to "=Alice", "s2" to "Bob", "s3" to "Carl", "s4" to "Dan")
        val csv = TranscriptExporter.export("Sync", hostileTurns, hostileNames, ExportFormat.CSV)
        assertTrue(csv.contains("\"'=Alice\""))
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"http://evil\"\")\""))
        assertTrue(csv.contains("\"'+1+2\""))
        assertTrue(csv.contains("\"'-cmd\""))
        assertTrue(csv.contains("\"'@SUM(A1:A2)\""))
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

    @Test
    fun sanitizeFileStemTransliteratesPolishAndPreventsCollisions() {
        val stemA = DictationFileHandoff.sanitizeFileStem("Spotkanie zespołu Łódź", "aaaa1111-bbbb")
        val stemB = DictationFileHandoff.sanitizeFileStem("Spotkanie zespołu Łódź", "cccc2222-dddd")
        assertEquals("spotkanie_zespolu_lodz_aaaa1111", stemA)
        assertEquals("spotkanie_zespolu_lodz_cccc2222", stemB)
        assertNotEquals(stemA, stemB)
        assertFalse(stemA.contains("ł"))
    }
}
