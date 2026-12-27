package com.notcherry.lfm3pocket

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPerfAndUiContractTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    @Test
    fun thinkingSanitizerCollapsesTrailingSpacesAndExcessBlankLines() {
        val cleaned = ThinkingSanitizer.clean("Hello   \n\n\n\nWorld\t\n\n\nEnd")
        assertEquals("Hello\n\nWorld\n\nEnd", cleaned.answer)
    }

    @Test
    fun composerDoesNotClearInputBeforeSendAcceptsAndMainActivityStaysThin() {
        val root = repoRoot()
        val mainActivity = root.resolve("app/src/main/java/com/notcherry/lfm3pocket/MainActivity.java").toFile()
        val lines = mainActivity.readLines()
        assertTrue("MainActivity must stay <= 600 lines (got ${lines.size})", lines.size <= 600)
        val mainSrc = lines.joinToString("\n")
        assertTrue(
            "MainActivity.send must return boolean indicating whether submit succeeded",
            mainSrc.contains("boolean send(String text)"),
        )

        val panelSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatPanel.kt").toFile().readText()
        val onSendIdx = panelSrc.indexOf("onSend = {")
        assertTrue("onSend handler missing", onSendIdx >= 0)
        val onSendBlock = panelSrc.substring(onSendIdx, panelSrc.indexOf("},", onSendIdx))
        assertTrue(
            "onSend must only clear input when send.test(text) succeeds",
            onSendBlock.contains("if (send.test(text)) input = \"\""),
        )
    }

    @Test
    fun markdownBodyDoesNotNestSelectionContainer() {
        val bodySrc =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/MarkdownBody.kt")
                .toFile()
                .readText()
        val blocksSrc =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/MarkdownBlocks.kt")
                .toFile()
                .readText()
        assertFalse(
            "MarkdownBody must not wrap CodeFence in a nested SelectionContainer",
            bodySrc.contains("SelectionContainer") || blocksSrc.contains("SelectionContainer"),
        )
        assertTrue(
            "CodeFence must support horizontal scrolling",
            bodySrc.contains("horizontalScroll(") || blocksSrc.contains("horizontalScroll("),
        )
    }
}
