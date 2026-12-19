package com.notcherry.lfm3pocket

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.performClick
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChatLiveStatusContractTest {
    @get:Rule val compose = createComposeRule()

    private val packageName = "com.notcherry.lfm3pocket"
    private val modeTag = "$packageName:id/chat_live_mode"
    private val statusTag = "$packageName:id/chat_live_status"
    private val progressTag = "$packageName:id/chat_live_progress"
    private val announcerTag = "$packageName:id/chat_live_announcer"

    private fun render(status: String) {
        compose.setContent {
            MaterialTheme { ChatLiveStatus(status, packageName) }
        }
    }

    @Test fun searchingAnnouncesProgressAndShowsSpinner() {
        val status = "Searching web · looking for useful sources"
        val label = "Web search · searching…"
        render(status)

        // #567: no permanent Mode strip above the composer.
        compose.onNodeWithTag(modeTag).assertDoesNotExist()
        compose.onNodeWithTag(statusTag).assertTextEquals(label)
        compose.onNodeWithTag(announcerTag).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label))
        assertEquals(1, compose.onAllNodesWithTag(progressTag).fetchSemanticsNodes().size)
    }

    @Test fun searchFailureClearlyLabelsLocalFallbackWhileActive() {
        val status = "Generating locally · web search unavailable"
        val label = "Local fallback · web search unavailable; answering locally…"
        render(status)

        compose.onNodeWithTag(modeTag).assertDoesNotExist()
        compose.onNodeWithTag(statusTag).assertTextEquals(label)
        compose.onNodeWithTag(announcerTag).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label))
        assertEquals(1, compose.onAllNodesWithTag(progressTag).fetchSemanticsNodes().size)
    }

    @Test fun completedResponseShowsOneStatusLineWithoutModeStrip() {
        val status = "Response complete · local model"
        render(status)

        compose.onNodeWithTag(modeTag).assertDoesNotExist()
        compose.onNodeWithTag(statusTag).assertTextEquals(status)
        assertEquals(0, compose.onAllNodesWithTag(progressTag).fetchSemanticsNodes().size)
    }

    @Test fun speakReplySitsUnderLastAnswerOnly() {
        // #567: Speak reply is a quiet action under the last answer,
        // not a button below the composer pill; older answers get none.
        var clicked = false
        compose.setContent {
            PocketTheme {
                ChatTurnList(
                    turns = listOf(
                        ChatSnapshot.Turn("assistant", "First answer.", null, emptyList(), false),
                        ChatSnapshot.Turn("user", "And then?", null, emptyList(), false),
                        ChatSnapshot.Turn("assistant", "Second answer.", null, emptyList(), false),
                    ),
                    packageName = packageName,
                    speakReply = SpeakReplyAction(
                        visible = true,
                        enabled = true,
                        label = "Speak reply",
                        onClick = { clicked = true },
                    ),
                )
            }
        }
        val speakTag = "$packageName:id/voice_speak"
        assertEquals(1, compose.onAllNodesWithTag(speakTag).fetchSemanticsNodes().size)
        compose.onNodeWithTag(speakTag).assertTextEquals("Speak reply")
        compose.onNodeWithTag(speakTag).performClick()
        assertTrue(clicked)
    }

    @Test fun speakReplyHiddenWithoutTarget() {
        compose.setContent {
            PocketTheme {
                ChatTurnList(
                    turns = listOf(
                        ChatSnapshot.Turn("assistant", "Answer.", null, emptyList(), false),
                    ),
                    packageName = packageName,
                    speakReply = SpeakReplyAction(visible = false, enabled = false),
                )
            }
        }
        compose.onNodeWithTag("$packageName:id/voice_speak").assertDoesNotExist()
    }
}
