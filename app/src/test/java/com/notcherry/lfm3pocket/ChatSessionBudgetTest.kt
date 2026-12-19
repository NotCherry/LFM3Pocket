package com.notcherry.lfm3pocket

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #573 budgeter wiring in ChatSession: estimate, overflow, window growth. */
class ChatSessionBudgetTest {
    private class Queue : Executor, ChatSession.Dispatcher {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.add(task) }
        override fun post(task: Runnable, delayMs: Long) { tasks.add(task) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private class Engine : InferenceEngine {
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
            sink?.onToken("Noted.")
            return null
        }
        override fun stop() { /* no-op fake */ }
        override fun resetStop() { /* no-op fake */ }
    }

    private fun session(
        engine: Engine,
        worker: Queue,
        ui: Queue,
        statuses: MutableList<String> = mutableListOf(),
    ) = ChatSession(
        engine, worker, ui, { 1L }, { _, _ -> emptyList() },
        { _, status, _ -> statuses.add(status) },
    )

    private fun send(session: ChatSession, worker: Queue, ui: Queue, text: String) {
        assertTrue(session.submit(text, "", "", false, "", 32))
        worker.drain()
        ui.drain()
    }

    @Test
    fun estimatedPromptTokensIncludesLedgerRenderForNextTurn() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine()
        val session = session(engine, worker, ui)
        val fresh = session.estimatedPromptTokens("brownie recipe", 0)
        send(session, worker, ui, "apple pie recipe")
        val estimate = session.estimatedPromptTokens("brownie recipe", 0)
        val ledgerRender = RequestLedger.render(
            session.ledgerEntries() + RequestLedger.entry(2, "brownie recipe"),
        )
        val ledgerTokens = PromptAssembler.estimateTokens(ledgerRender)
        assertTrue("ledger render is material: $ledgerTokens", ledgerTokens > 40)
        assertTrue(
            "estimate $estimate must cover ledger $ledgerTokens over fresh $fresh",
            estimate >= fresh + ledgerTokens,
        )
        // The real next-turn prompt estimate agrees with the preview scale.
        send(session, worker, ui, "brownie recipe")
        val actual = PromptAssembler.estimateTokens(engine.prompts.last())
        assertTrue("preview $estimate vs actual $actual", estimate >= actual - 8)
    }

    @Test
    fun historyWindowGrowsBeyondOldFixedEightWhenBudgetAllows() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine()
        val session = session(engine, worker, ui)
        for (i in 1..6) send(session, worker, ui, "question number $i")
        val prompt = engine.prompts.last()
        // 11 messages before the last answer: old window kept only 8.
        assertTrue(prompt.contains("question number 1"))
        assertTrue(prompt.contains("question number 6"))
    }

    @Test
    fun overflowFailsVisiblyAndNeverCallsEngine() {
        val worker = Queue(); val ui = Queue()
        val engine = Engine()
        val statuses = mutableListOf<String>()
        val session = session(engine, worker, ui, statuses)
        session.setInferenceSettingsSupplier { InferenceSettings(1024, 4, 512) }
        send(session, worker, ui, "word ".repeat(6000))
        assertEquals("no generation on overflow", 0, engine.prompts.size)
        assertTrue(
            "visible failure status: $statuses",
            statuses.any { it.contains("too large", ignoreCase = true) },
        )
    }
}
