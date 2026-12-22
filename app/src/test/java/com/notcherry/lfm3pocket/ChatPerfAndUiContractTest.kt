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
            "MainActivity.send must clear composer input only when submit succeeds",
            mainSrc.contains("chatPanel.clearComposerInput();"),
        )

        val panelSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatPanel.kt").toFile().readText()
        val onSendIdx = panelSrc.indexOf("onSend = {")
        assertTrue("onSend handler missing", onSendIdx >= 0)
        val onSendBlock = panelSrc.substring(onSendIdx, panelSrc.indexOf("},", onSendIdx))
        assertFalse("onSend must not clear input before submit accepts", onSendBlock.contains("input = \"\""))
    }

    @Test
    fun markdownBodyDoesNotNestSelectionContainer() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/MarkdownBody.kt")
                .toFile()
                .readText()
        assertFalse(
            "MarkdownBody must not wrap CodeFence in a nested SelectionContainer",
            src.contains("SelectionContainer"),
        )
        assertTrue(
            "CodeFence must support horizontal scrolling",
            src.contains("horizontalScroll("),
        )
    }
}
