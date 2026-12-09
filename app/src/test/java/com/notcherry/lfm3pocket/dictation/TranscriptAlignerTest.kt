package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAlignerTest {

    @Test
    fun alignsWordsIntoConsecutiveSpeakerTurns() {
        val words = listOf(
            TimedWord("Hello", 0, 400),
            TimedWord("team", 450, 900),
            TimedWord("Ready", 1_500, 1_900),
            TimedWord("now.", 1_950, 2_400),
        )
        val segments = listOf(
            DiarizationSegment("speaker_1", 0, 1_000),
            DiarizationSegment("speaker_2", 1_400, 2_500),
        )

        val turns = TranscriptAligner.align(words, segments)
        assertEquals(2, turns.size)
        assertEquals("speaker_1", turns[0].speakerId)
        assertEquals("Hello team", turns[0].text)
        assertEquals(0L, turns[0].startMs)
        assertEquals(900L, turns[0].endMs)

        assertEquals("speaker_2", turns[1].speakerId)
        assertEquals("Ready now.", turns[1].text)
    }

    @Test
    fun tagsDualSpeakerOverlapWhenSecondaryExceedsThreshold() {
        val words = listOf(
            TimedWord("Yes", 1_000, 1_500),
            TimedWord("exactly", 1_550, 2_000),
        )
        val segments = listOf(
            DiarizationSegment("speaker_1", 900, 2_100),
            DiarizationSegment("speaker_2", 1_000, 1_450),
        )

        val turns = TranscriptAligner.align(words, segments)
        assertEquals(2, turns.size)
        assertEquals("speaker_1", turns[0].speakerId)
        assertEquals("speaker_2", turns[0].overlapSpeakerId)
        assertEquals("Yes", turns[0].text)

        assertEquals("speaker_1", turns[1].speakerId)
        assertNull(turns[1].overlapSpeakerId)
        assertEquals("exactly", turns[1].text)
    }

    @Test
    fun usesCollarFallbackForBoundaryJitterAndUnknownOutsideCollar() {
        val words = listOf(
            TimedWord("Near", 1_200, 1_400),
            TimedWord("Far", 5_000, 5_300),
        )
        val segments = listOf(
            DiarizationSegment("speaker_1", 0, 1_000),
        )

        val turns = TranscriptAligner.align(words, segments, collarMs = 350L)
        assertEquals(2, turns.size)
        assertEquals("speaker_1", turns[0].speakerId)
        assertEquals(TranscriptAligner.UNKNOWN_SPEAKER_ID, turns[1].speakerId)
    }

    @Test
    fun smoothsSingleWordIslandBetweenSameSpeaker() {
        val words = listOf(
            TimedWord("This", 0, 300),
            TimedWord("is", 350, 500),
            TimedWord("smooth", 550, 900),
        )
        val segments = listOf(
            DiarizationSegment("speaker_1", 0, 340),
            DiarizationSegment("speaker_2", 345, 510),
            DiarizationSegment("speaker_1", 520, 950),
        )

        val turns = TranscriptAligner.align(words, segments)
        assertEquals(1, turns.size)
        assertEquals("speaker_1", turns[0].speakerId)
        assertEquals("This is smooth", turns[0].text)
    }

    @Test
    fun returnsEmptyListOnBlankOrEmptyWords() {
        assertTrue(TranscriptAligner.align(emptyList(), emptyList()).isEmpty())
        assertTrue(TranscriptAligner.align(listOf(TimedWord("   ", 0, 100)), emptyList()).isEmpty())
    }
}
