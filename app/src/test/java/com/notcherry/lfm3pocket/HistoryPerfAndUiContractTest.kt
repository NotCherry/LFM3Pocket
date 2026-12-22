package com.notcherry.lfm3pocket

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPerfAndUiContractTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    @Test
    fun searchSnippetBatchesConsecutiveSpansAndStripsMarkup() {
        val base = SpanStyle(fontWeight = FontWeight.Normal)
        val highlight = SpanStyle(fontWeight = FontWeight.Bold)
        val raw =
            "hello ${HistoryFtsQuery.SNIPPET_HIGHLIGHT_START}world" +
                "${HistoryFtsQuery.SNIPPET_HIGHLIGHT_END} [cite:doc1] today"
        val annotated = historySearchSnippetAnnotated(raw, base, highlight)

        assertEquals("hello world   today", annotated.text)
        assertEquals(3, annotated.spanStyles.size)
        assertEquals(0, annotated.spanStyles[0].start)
        assertEquals(6, annotated.spanStyles[0].end)
        assertEquals(base, annotated.spanStyles[0].item)
        assertEquals(6, annotated.spanStyles[1].start)
        assertEquals(11, annotated.spanStyles[1].end)
        assertEquals(highlight, annotated.spanStyles[1].item)
        assertEquals(11, annotated.spanStyles[2].start)
        assertEquals(annotated.text.length, annotated.spanStyles[2].end)
        assertEquals(base, annotated.spanStyles[2].item)
    }

    @Test
    fun historyActivityUsesSingleQueryAndReusesMainActivityTask() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/HistoryActivity.kt")
                .toFile()
                .readText()
        assertTrue(src.contains("dao.conversationPreviews()"))
        assertFalse(src.contains("dao.messages(conversation.id).lastOrNull()"))
        val clearTopCount =
            Regex("FLAG_ACTIVITY_CLEAR_TOP or Intent\\.FLAG_ACTIVITY_SINGLE_TOP")
                .findAll(src)
                .count()
        assertEquals(2, clearTopCount)
        assertTrue(src.indexOf("super.onDestroy()") < src.indexOf("worker.shutdown()"))
    }

    @Test
    fun historyScreenHandlesBackSwipeCommitAndStatusBarInsets() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/HistoryScreen.kt")
                .toFile()
                .readText()
        assertTrue(src.contains("BackHandler(enabled = selected != null)"))
        assertTrue(src.contains("DisposableEffect(Unit)"))
        assertTrue(src.contains("onDispose { pendingDelete?.let { onDeleteConversation(it.id) } }"))
        assertTrue(src.contains(".statusBarsPadding()"))
        assertFalse(src.contains(".systemBarsPadding()"))
        assertTrue(src.contains("history_search_clear"))
        assertTrue(src.contains("remember(selected.outcomes)"))
    }

    @Test
    fun historyRepositoryAvoidsFullTableScans() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/HistoryRepository.kt")
                .toFile()
                .readText()
        assertTrue(src.contains("dao.unbackfilledUserMessages(conversationId)"))
        assertFalse(src.contains("dao.messages(conversationId).last()"))
    }

    @Test
    fun composeHostScreensAvoidDoubleNavInsetsAndExposeModelSwitcherButton() {
        val src =
            repoRoot()
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/ComposeHostScreens.kt")
                .toFile()
                .readText()
        assertEquals(2, Regex("\\.statusBarsPadding\\(\\)").findAll(src).count())
        assertEquals(1, Regex("\\.systemBarsPadding\\(\\)").findAll(src).count())
        assertTrue(src.contains(".clickable(role = Role.Button)"))
        assertTrue(src.contains(".semantics { contentDescription = modelName }"))
    }
}
