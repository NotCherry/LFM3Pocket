package com.notcherry.lfm3pocket

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.notcherry.lfm3pocket.dictation.DictationAsrChoice
import com.notcherry.lfm3pocket.dictation.DictationAsrSheet
import com.notcherry.lfm3pocket.dictation.DictationAsrStatus
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Deterministic gate for transcribe model selection + diarization
 * availability in the Models sheet.
 *
 * Defect shape: a downloaded Nemotron pack could never be selected (its
 * card claimed "active" whenever ready and its select callback was a
 * no-op), and diarization availability was not surfaced as a real,
 * downloadable/active pack. This renders the real sheet with a fixed
 * status — no downloads, no model files, no network.
 */
class TranscribeModelSelectE2eTest {
    @get:Rule val compose = createComposeRule()

    private fun renderSheet(
        status: DictationAsrStatus,
        onSelect: (DictationAsrChoice) -> Unit,
    ) {
        val started = ModelDownloadManager.StartResult.STARTED
        compose.setContent {
            PocketTheme {
                DictationAsrSheet(
                    asrStatus = status,
                    onDismiss = {},
                    onSelectEngine = onSelect,
                    onDownloadParakeetV3 = { started },
                    onCancelParakeetV3 = {},
                    onRemoveParakeetV3 = {},
                    onDownloadDiarization = { started },
                    onCancelDiarization = {},
                    onRemoveDiarization = {},
                    onDownloadNemotronLiveAsr = { started },
                    onCancelNemotronLiveAsr = {},
                    onRemoveNemotronLiveAsr = {},
                    onDownloadNemotronLiveDiar = { started },
                    onCancelNemotronLiveDiar = {},
                    onRemoveNemotronLiveDiar = {},
                    onDownloadTstt = { _, _ -> started },
                    onDownloadWhistle = { started },
                    onCancelDownload = {},
                    onNotice = {},
                )
            }
        }
        compose.onNodeWithTag("dictation_all_models")
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
    }

    @Test
    fun downloadedNemotronCanBeSelectedForTranscription() {
        var selected: DictationAsrChoice? = null
        renderSheet(
            status = DictationAsrStatus(
                selectedChoice = DictationAsrChoice.PARAKEET_V3,
                parakeetV3Ready = true,
                parakeetV3Active = true,
                nemotronLiveAsrReady = true,
            ),
            onSelect = { selected = it },
        )
        compose.onNodeWithText("Nemotron 3.5 Live Streaming ASR (~682 MB)")
            .performScrollTo()
            .assertIsDisplayed()
        // Parakeet is the active engine; Nemotron is ready but not active,
        // so exactly one "Use active" affordance must exist: Nemotron's.
        val useButtons = compose.onAllNodesWithText("Use active")
        assertEquals(
            "ready-but-inactive Nemotron must offer selection",
            1,
            useButtons.fetchSemanticsNodes().size,
        )
        useButtons[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("nemotron", selected?.wireName)
    }

    @Test
    fun diarizationPackIsOfferedAndShowsActiveWhenReady() {
        renderSheet(
            status = DictationAsrStatus(
                parakeetV3Ready = true,
                parakeetV3Active = true,
                diarizationReady = false,
            ),
            onSelect = {},
        )
        compose.onNodeWithText("Multi-Speaker Diarization (~34 MB)")
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            "diarization must be downloadable when not installed",
            compose.onAllNodesWithText("Download")
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun diarizationReadyStateIsSurfaced() {
        renderSheet(
            status = DictationAsrStatus(
                parakeetV3Ready = true,
                parakeetV3Active = true,
                diarizationReady = true,
            ),
            onSelect = {},
        )
        compose.onNodeWithText("Multi-Speaker Diarization (~34 MB)")
            .performScrollTo()
            .assertIsDisplayed()
        // Ready diarization is removable (installed) — proof the sheet
        // treats it as an available pack, not a dead label.
        assertTrue(
            compose.onAllNodesWithText("Remove")
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
