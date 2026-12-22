package com.notcherry.lfm3pocket.dictation

import com.notcherry.lfm3pocket.SpeechInputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the POCO defects: Nemotron downloaded and shown
 * "Active" yet Transcribe could not be hit and it could not be selected
 * for a saved recording, and downloaded speaker diarization never ran.
 */
class DictationModelSelectionTest {

    @Test
    fun nemotronOnlyDownloadedIsAReadyTranscribeBackend() {
        val resolved = OfflineSttDictationEngine.resolveActiveBackend(
            choice = DictationAsrChoice.AUTO,
            parakeetV3Ready = false,
            tsttReady = false,
            whistleReady = false,
            nemotronReady = true,
        )
        assertTrue(resolved.nemotronActive)
        assertTrue(resolved.hasReadyBackend)

        val status = DictationAsrStatus(
            nemotronLiveAsrReady = true,
            nemotronActive = resolved.nemotronActive,
        )
        assertTrue(status.hasReadyBackend)
    }

    @Test
    fun explicitNemotronChoiceWinsOverOtherDownloadedModels() {
        val resolved = OfflineSttDictationEngine.resolveActiveBackend(
            choice = DictationAsrChoice.NEMOTRON,
            parakeetV3Ready = true,
            tsttReady = true,
            whistleReady = true,
            nemotronReady = true,
        )
        assertTrue(resolved.nemotronActive)
        assertFalse(resolved.parakeetV3Active)
        assertEquals(null, resolved.speechBackend)
    }

    @Test
    fun removedSelectedModelFallsBackInsteadOfDeadEndingTranscribe() {
        val resolved = OfflineSttDictationEngine.resolveActiveBackend(
            choice = DictationAsrChoice.NEMOTRON,
            parakeetV3Ready = false,
            tsttReady = true,
            whistleReady = false,
            nemotronReady = false,
        )
        assertEquals(SpeechInputMode.TSTT_STT, resolved.speechBackend)
        assertTrue(resolved.hasReadyBackend)
    }

    @Test
    fun autoPrefersMultilingualModelsOverEnglishOnlyPacks() {
        val resolved = OfflineSttDictationEngine.resolveActiveBackend(
            choice = DictationAsrChoice.AUTO,
            parakeetV3Ready = false,
            tsttReady = true,
            whistleReady = true,
            nemotronReady = true,
        )
        assertTrue(resolved.nemotronActive)
    }

    @Test
    fun nemotronChoiceWireRoundTrips() {
        assertEquals(
            DictationAsrChoice.NEMOTRON,
            DictationAsrChoice.fromWire(DictationAsrChoice.NEMOTRON.wireName),
        )
        assertEquals(DictationAsrChoice.AUTO, DictationAsrChoice.fromWire("unknown"))
    }

    @Test
    fun eitherDiarizationPackCountsAsAvailableForSavedRecordings() {
        assertTrue(DictationAsrStatus(diarizationReady = true).diarizationAvailable)
        assertTrue(DictationAsrStatus(nemotronLiveDiarReady = true).diarizationAvailable)
        assertFalse(DictationAsrStatus().diarizationAvailable)
    }

    @Test
    fun groupWordsIntoTurnsSplitsOnLongPausesOnly() {
        val words = listOf(
            TimedWord("hello", 0L, 300L),
            TimedWord("there", 400L, 700L),
            TimedWord("later", 3_000L, 3_400L),
            TimedWord("again", 3_500L, 3_900L),
        )
        val turns = OfflineSttDictationEngine.groupWordsIntoTurns(words)
        assertEquals(2, turns.size)
        assertEquals("hello there", turns[0].text)
        assertEquals(0L, turns[0].startMs)
        assertEquals(700L, turns[0].endMs)
        assertEquals("later again", turns[1].text)
        assertTrue(turns.all { it.speakerId == "speaker_1" })
        assertTrue(OfflineSttDictationEngine.groupWordsIntoTurns(emptyList()).isEmpty())
    }
}
