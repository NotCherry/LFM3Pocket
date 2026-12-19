package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import java.util.function.LongSupplier

/**
 * Issue #565: a turn checkpointed mid-tool-call (process death before the
 * closing tags) persisted raw `<tool_call>` markup, which then rendered
 * verbatim in the restored chat bubble and the History preview next to the
 * proper Timer card. Raw protocol markup must not survive any boundary:
 * stripper, partial checkpoint, terminal save, or restore.
 */
class ToolCallMarkupLeakTest {
    // Exact shape captured on the POCO: unclosed block, no </function>.
    private val interruptedMarkup =
        "<tool_call>\n<function=set_timer>\n<parameter=seconds>\n300\n</parameter>\n" +
            "<parameter=label>\n5 minutes\n</parameter>\n"

    @Test
    fun stripRemovesUnclosedInterruptedToolCall() {
        assertEquals("", ModelToolBridge.stripToolCallMarkup(interruptedMarkup))
    }

    @Test
    fun stripKeepsProseAroundToolCall() {
        val raw = "Setting that up.\n" + interruptedMarkup
        assertEquals("Setting that up.", ModelToolBridge.stripToolCallMarkup(raw))
    }

    @Test
    fun stripRemovesStrayParameterFragments() {
        assertEquals(
            "Done.",
            ModelToolBridge.stripToolCallMarkup(
                "Done. <parameter=seconds>300</parameter>",
            ),
        )
        assertEquals(
            "Done.",
            ModelToolBridge.stripToolCallMarkup("Done. <parameter=seconds>300"),
        )
    }

    private class Queue : Executor, ChatSession.Dispatcher {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) {
            tasks.add(task)
        }

        override fun post(work: Runnable, delayMs: Long) {
            tasks.add(work)
        }

        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class MarkupEngine(private val token: String) : InferenceEngine {
        override fun loadModel(modelPath: String?, projectorPath: String?): Long = 1L
        override fun unloadModel(handle: Long) = Unit
        override fun generate(
            handle: Long,
            prompt: String?,
            mediaPath: String?,
            maxTokens: Int,
            sink: InferenceEngine.TokenSink?,
        ): String? {
            sink?.onToken(token)
            return null
        }

        override fun stop() = Unit
        override fun resetStop() = Unit
    }

    private class RecordingPersistence : ChatSession.Persistence {
        val partials = mutableListOf<String>()
        val saved = mutableListOf<ChatSession.CompletedTurn>()

        override fun updatePartial(
            turnId: String,
            assistantText: String,
            reasoning: String?,
            atMs: Long,
        ) {
            partials.add(assistantText)
        }

        override fun save(turn: ChatSession.CompletedTurn) {
            saved.add(turn)
        }
    }

    private fun session(
        engine: InferenceEngine,
        worker: Queue,
        ui: Queue,
        persistence: ChatSession.Persistence,
    ): ChatSession = ChatSession(
        engine,
        worker,
        ui,
        LongSupplier { 1L },
        ChatSession.Search { _, _ -> emptyList() },
        persistence,
        ChatSession.Listener { _, _, _ -> },
    )

    @Test
    fun restoreStripsLegacyInterruptedMarkup() {
        val worker = Queue()
        val ui = Queue()
        val session = session(MarkupEngine(""), worker, ui, RecordingPersistence())
        session.restore(
            listOf(
                ChatSession.RestoredMessage(
                    "user", "Set a timer for 5 minutes", null, "COMPLETED", null,
                ),
                ChatSession.RestoredMessage(
                    "assistant", interruptedMarkup, "turn-1", "INTERRUPTED", null,
                ),
            ),
        )
        val snapshot = session.snapshot()
        assertEquals(2, snapshot.turns.size)
        assertEquals("", snapshot.turns[1].text)
        assertTrue(snapshot.turns[1].interrupted)
        assertFalse(FlatTranscript.format(snapshot).contains("tool_call"))
    }

    @Test
    fun partialCheckpointAndTerminalSaveNeverStoreMarkup() {
        val worker = Queue()
        val ui = Queue()
        val persistence = RecordingPersistence()
        // No tool host installed: the tool loop never engages, yet a
        // spontaneous tool call still must not reach storage or the bubble.
        val session = session(
            MarkupEngine("On it.\n$interruptedMarkup"),
            worker,
            ui,
            persistence,
        )
        assertTrue(session.submit("Set a timer for 5 minutes", "", "", false, "", 32))
        worker.drain()
        ui.drain()
        assertTrue(persistence.partials.isNotEmpty())
        persistence.partials.forEach { partial ->
            assertFalse(partial.contains("tool_call"))
            assertFalse(partial.contains("set_timer"))
        }
        assertEquals(1, persistence.saved.size)
        assertEquals("On it.", persistence.saved[0].assistantText)
        assertEquals("On it.", session.snapshot().turns[1].text)
    }
}
