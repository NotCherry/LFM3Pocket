package com.notcherry.lfm3pocket.dictation

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationPerfAndSafetyTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    @Test
    fun liveMeterStateUsesContentEqualityForBars() {
        val a = DictationSessionController.LiveMeterState(
            elapsedMs = 1200L,
            speechActive = true,
            bars = floatArrayOf(0.1f, 0.5f, 0.9f),
        )
        val b = DictationSessionController.LiveMeterState(
            elapsedMs = 1200L,
            speechActive = true,
            bars = floatArrayOf(0.1f, 0.5f, 0.9f),
        )
        val c = DictationSessionController.LiveMeterState(
            elapsedMs = 1200L,
            speechActive = true,
            bars = floatArrayOf(0.1f, 0.4f, 0.9f),
        )
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun dictationDatabaseUsesUpsertToAvoidCascadeWipes() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/MeetingTranscriptDatabase.kt")
                .toFile()
                .readText()
        assertTrue(src.contains("@Upsert\n    fun upsertSession(session: MeetingSessionEntity)"))
        assertFalse(
            src.contains("@Insert(onConflict = OnConflictStrategy.REPLACE)\n    fun upsertSession"),
        )
    }

    @Test
    fun dictationPerformanceAndAudioContractsHold() {
        val root = repoRoot()
        val controllerSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationSessionController.kt")
                .toFile().readText()
        assertTrue(controllerSrc.contains("val liveMeter: StateFlow<LiveMeterState>"))
        assertFalse(controllerSrc.contains("val liveBars:"))
        val updateIdx = controllerSrc.indexOf("fun refreshSessions(")
        val endIdx = controllerSrc.indexOf("\n    fun startRecording()", updateIdx)
        val refreshBlock = controllerSrc.substring(updateIdx, endIdx)
        val casStart = refreshBlock.indexOf("_state.update {")
        assertTrue(
            "loadBundle must run outside _state.update CAS loop",
            !refreshBlock.substring(casStart).contains("repository.loadBundle"),
        )

        val liveSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationLiveMode.kt")
                .toFile().readText()
        assertTrue(liveSrc.contains("private fun LiveMeterPanel("))
        assertTrue(liveSrc.contains("LiveMeterPanel(controller.liveMeter)"))
        assertTrue(liveSrc.contains("meterFlow.collectAsState()"))

        val playerSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationAudioPlayer.kt")
                .toFile().readText()
        assertTrue(playerSrc.contains("AUDIOFOCUS_GAIN_TRANSIENT"))
        assertTrue(playerSrc.contains("abandonAudioFocus()"))

        val recorderSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationAudioRecorder.kt")
                .toFile().readText()
        assertTrue(recorderSrc.contains("WRITE_BUFFER_BYTES = 16_384"))

        val screenSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationScreen.kt")
                .toFile().readText()
        assertTrue(screenSrc.contains("player.close()"))
        assertTrue(screenSrc.contains(".statusBarsPadding()"))
        assertFalse(screenSrc.contains(".systemBarsPadding()"))

        val sheetsSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/dictation/DictationSheets.kt")
                .toFile().readText()
        assertTrue(sheetsSrc.contains("allTurns.take(25)"))
        assertTrue(sheetsSrc.contains("buildFullExport()"))
    }
}
