package com.notcherry.lfm3pocket

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #571 ledger wiring in ChatSession: suffix render, lifecycle, voice hook. */
class ChatSessionLedgerTest {
    private class Queue : Executor, ChatSession.Dispatcher {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.add(task) }
        override fun post(task: Runnable, delayMs: Long) { tasks.add(task) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private class Engine(private val reply: (String) -> String) : InferenceEngine {
        val prompts = mutableListOf<String>()
        override fun loadModel(modelPath: String?, projectorPath: String?): Long = 1
        override fun unloadModel(handle: Long) { /* no-op fake */ }
        override fun generate(
            handle: Long,
            prompt: String?,
            mediaPath: String?,
            maxTokens: Int,
            sink: InferenceEngine.TokenSink?,
        ): String? {
            prompts.add(prompt.orEmpty())
            sink?.onToken(reply(prompt.orEmpty()))
            return null
        }
        override fun stop() { /* no-op fake */ }
        override fun resetStop() { /* no-op fake */ }
    }

    private fun session(engine: Engine, worker: Queue, ui: Queue) = ChatSession(
        engine, worker, ui, { 1L }, { _, _ -> emptyList() }, { _, _, _ -> },
    )

    private fun send(session: ChatSession, worker: Queue, ui: Queue, text: String) {
        assertTrue(session.submit(text, "", "", false, "", 32))
        worker.drain()
        ui.drain()
    }

    @Test
    fun firstTurnPromptHasNoLedgerSecondTurnRendersSuffixBeforeAssistant() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { "Noted." }
        val session = session(engine, worker, ui)
        send(session, worker, ui, "apple pie recipe")
        assertFalse("turn 1 byte-identical: no ledger", engine.prompts[0].contains("[Internal memory"))
        assertEquals(1, session.ledgerEntries().size)
        send(session, worker, ui, "brownie recipe")
        val prompt = engine.prompts[1]
        assertTrue(prompt.contains("REQ-1 [open] apple pie recipe"))
        assertTrue(prompt.contains("REQ-2 [open] brownie recipe"))
        // Suffix placement: after history, immediately before assistant header.
        assertTrue(prompt.indexOf("[Internal memory") > prompt.indexOf("brownie recipe"))
        assertTrue(prompt.endsWith("<|im_end|>\n<|im_start|>assistant\n"))
        assertEquals(listOf(1L, 2L), session.ledgerEntries().map { it.seq })
    }

    @Test
    fun clearEmptiesLedgerAndRestoreDerivesOrUsesPersistedEntries() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { "Noted." }
        val session = session(engine, worker, ui)
        send(session, worker, ui, "apple pie recipe")
        send(session, worker, ui, "brownie recipe")
        session.clear()
        assertTrue(session.ledgerEntries().isEmpty())
        send(session, worker, ui, "lemon tart")
        assertEquals(listOf("lemon tart"), session.ledgerEntries().map { it.text })

        val restored = session(Engine { "Noted." }, Queue(), Queue())
        restored.restore(
            listOf(
                ChatSession.RestoredMessage("user", "apple pie recipe", null, "COMPLETED", null),
                ChatSession.RestoredMessage("assistant", "Noted.", null, "COMPLETED", null),
                ChatSession.RestoredMessage("user", "remember: no cinnamon", null, "COMPLETED", null),
            ),
            "", 0,
        )
        assertEquals(2, restored.ledgerEntries().size)
        assertTrue(restored.ledgerEntries()[1].pinned)

        val persisted = session(Engine { "Noted." }, Queue(), Queue())
        persisted.restore(
            listOf(ChatSession.RestoredMessage("user", "x", null, "COMPLETED", null)),
            "summary", 1,
            listOf(RequestLedger.entry(7, "brownie recipe [+voice recording]")),
        )
        assertEquals(listOf(7L), persisted.ledgerEntries().map { it.seq })
    }

    @Test
    fun manualCompactKeepsLedgerEntries() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { prompt ->
            if (prompt.contains("Summarize this conversation")) "User asked for recipes." else "Noted."
        }
        val session = session(engine, worker, ui)
        repeat(4) { send(session, worker, ui, "recipe number $it") }
        assertTrue(session.requestCompact(64))
        worker.drain(); ui.drain()
        assertTrue(session.hasSummary())
        assertEquals(4, session.ledgerEntries().size)
        send(session, worker, ui, "what did I ask for?")
        val prompt = engine.prompts.last()
        assertTrue(prompt.contains("Earlier conversation summary"))
        assertTrue(prompt.contains("REQ-1 [open] recipe number 0"))
    }

    @Test
    fun voiceTurnLedgerEntryUsesFinalTranscript() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { prompt ->
            if (prompt.contains("Perform ASR")) "brownie recipe" else "Noted."
        }
        val session = session(engine, worker, ui)
        send(session, worker, ui, "apple pie recipe")
        assertTrue(
            session.submit(
                "", listOf(ChatSession.Attachment("/tmp/voice.wav", ChatSession.AttachmentKind.VOICE_RECORDING)),
                false, "", 32,
            ),
        )
        worker.drain(); ui.drain()
        assertEquals("brownie recipe [+voice recording]", session.ledgerEntries().last().text)
        assertTrue(engine.prompts.last().contains("REQ-2 [open] brownie recipe"))
    }

    @Test
    fun recallAnswerMissingEarlierRequestIsRepairedDeterministically() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { prompt ->
            when {
                prompt.contains("What did I ask") -> "You asked for a brownie recipe."
                prompt.contains("o co prosiłem") -> "Prosiłeś o brownie."
                else -> "Noted."
            }
        }
        val session = session(engine, worker, ui)
        send(session, worker, ui, "apple pie recipe")
        send(session, worker, ui, "brownie recipe")
        val generationsBefore = engine.prompts.size
        send(session, worker, ui, "What did I ask for?")
        // Repair is a deterministic append: exactly one generation for the turn.
        assertEquals(generationsBefore + 1, engine.prompts.size)
        val answer = session.snapshot().turns.last().text
        assertTrue(answer, answer.contains("brownie recipe"))
        assertTrue(answer, answer.contains("Also requested earlier:\n- REQ-1: apple pie recipe"))
        // Polish recall trigger gets the Polish repair header (no ToolHost here).
        send(session, worker, ui, "Wymień wszystko, o co prosiłem.")
        val polishAnswer = session.snapshot().turns.last().text
        assertTrue(polishAnswer, polishAnswer.contains("Wcześniej proszono także o:"))
        assertTrue(polishAnswer, polishAnswer.contains("- REQ-1: apple pie recipe"))
    }

    @Test
    fun completeRecallAndNonRecallAnswersAreNotRepaired() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine { prompt ->
            if (prompt.contains("list my requests")) {
                "REQ-1 apple pie recipe and REQ-2 brownie recipe."
            } else {
                "Noted."
            }
        }
        val session = session(engine, worker, ui)
        send(session, worker, ui, "apple pie recipe")
        send(session, worker, ui, "brownie recipe")
        send(session, worker, ui, "lemon tart recipe")
        assertFalse(session.snapshot().turns.last().text.contains("Also requested earlier"))
        send(session, worker, ui, "list my requests")
        val answer = session.snapshot().turns.last().text
        // Lemon tart (REQ-3) is missing from the scripted answer, so it is appended;
        // the two mentioned entries are not duplicated in the repair section.
        assertTrue(answer, answer.contains("- REQ-3: lemon tart recipe"))
        assertFalse(answer, answer.contains("- REQ-1:"))
        assertFalse(answer, answer.contains("- REQ-2:"))
    }
}
