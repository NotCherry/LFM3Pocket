package com.notcherry.lfm3pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Contract tests for PR 4a Stillwater P1 touch floor, status copy, partial reply speech, and dialog styling. */
class Pr4aStillwaterContractTest {
    @Test
    fun toolRowAndReasoningRailKeepMinimumInteractiveTouchTargetAndKeyedState() {
        val source = read("app/src/main/java/com/notcherry/lfm3pocket/ChatToolTimeline.kt")
        val toolRowStart = source.indexOf("private fun ToolCallStepRow(")
        val railStart = source.indexOf("fun ReasoningRail(")
        assertTrue(toolRowStart >= 0 && railStart > toolRowStart)
        val toolRowBody = source.substring(toolRowStart, railStart)
        val railBody = source.substring(railStart)

        assertTrue(
            "ToolCallStepRow must keep .minimumInteractiveComponentSize()",
            toolRowBody.contains(".minimumInteractiveComponentSize()"),
        )
        assertTrue(
            "ReasoningRail must keep .minimumInteractiveComponentSize()",
            railBody.contains(".minimumInteractiveComponentSize()"),
        )
        assertTrue(
            "ReasoningRail must accept a key parameter",
            railBody.contains("key: Any? = null"),
        )
        assertTrue(
            "ReasoningRail must key remember(key) instead of unkeyed remember",
            railBody.contains("remember(key) { mutableStateOf(false) }"),
        )
    }

    @Test
    fun generatingOfflineCopyIsAccurateAcrossAllLocales() {
        val expectedByLocale =
            mapOf(
                "app/src/main/res/values/strings.xml" to "preparing response",
                "app/src/main/res/values-de/strings.xml" to "wird vorbereitet",
                "app/src/main/res/values-es/strings.xml" to "preparando la respuesta",
                "app/src/main/res/values-pl/strings.xml" to "przygotowuję odpowiedź",
                "app/src/main/res/values-pt-rBR/strings.xml" to "preparando a resposta",
            )
        val entryRegex = Regex("""<string name="chat_status_generating_offline">([^<]+)</string>""")
        for ((relativePath, forbidden) in expectedByLocale) {
            val match = entryRegex.find(read(relativePath))
            assertNotNull("Missing chat_status_generating_offline in $relativePath", match)
            val value = match!!.groupValues[1]
            assertFalse(
                "Misleading preparing copy still present in $relativePath: $value",
                value.contains(forbidden, ignoreCase = true),
            )
        }
    }

    @Test
    fun cancelledPartialReplyStillNotifiesAssistantReplyWhileToolProposalsStayCompletedOnly() {
        val source = read("app/src/main/java/com/notcherry/lfm3pocket/ModelRuntime.java")
        val saveTurnStart = source.indexOf("private void saveTurn(ChatSession.CompletedTurn turn)")
        val saveTurnEnd = source.indexOf("String title = historyTitle;", saveTurnStart)
        assertTrue(saveTurnStart >= 0 && saveTurnEnd > saveTurnStart)
        val block = source.substring(saveTurnStart, saveTurnEnd)

        assertFalse(
            "saveTurn must not skip onAssistantReply for CANCELLED partial replies",
            block.contains("TerminalState.CANCELLED"),
        )
        assertTrue(block.contains("ui.onAssistantReply(lastAssistant)"))
        assertTrue(
            "proposeToolsFromAssistant must stay gated on COMPLETED",
            block.contains("\"COMPLETED\".equals(") && block.contains("proposeToolsFromAssistant("),
        )
    }

    @Test
    fun voiceCaptureDialogUsesStillwaterShowDialogAndPreservesLifecycleGuards() {
        val source = read("app/src/main/java/com/notcherry/lfm3pocket/VoiceCaptureDialog.kt")
        assertTrue(source.contains("StillwaterUi.showDialog(builder)"))
        assertFalse("VoiceCaptureDialog must not bypass StillwaterUi.showDialog", source.contains("dialog.show()"))
        assertTrue(source.contains("activity.isFinishing || activity.isDestroyed"))
        assertTrue(source.contains("if (dialog.isShowing) dialog.dismiss()"))
        assertTrue(source.contains("StillwaterUi.styleBoxedInput(this)"))
    }

    @Test
    fun composeHostScreensAvoidOffScale28dpRadius() {
        val source = read("app/src/main/java/com/notcherry/lfm3pocket/ComposeHostScreens.kt")
        assertFalse(source.contains("RoundedCornerShape(28.dp)"))
    }

    private fun read(relativePath: String): String =
        repoRoot().resolve(relativePath).toFile().readText(Charsets.UTF_8)

    private fun repoRoot(): Path {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        assertNotNull("settings.gradle", dir)
        return dir!!
    }
}
