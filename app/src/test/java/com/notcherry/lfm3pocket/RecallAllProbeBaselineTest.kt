package com.notcherry.lfm3pocket

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #572 recall-all probe, flipped by the #571 request ledger.
 *
 * Baseline (pre-ledger, pinned by PR #574): prompt assembly renders only
 * the last `PROMPT_HISTORY_WINDOW = 8` messages, so presence plateaued at
 * 3/N (3/10 at N=10) and apple pie was gone by the 4th request.
 *
 * With the ledger rendered at the prompt suffix, every earlier request is
 * present again: expected presence is N/N at every N, including the probe
 * turn itself as the newest entry. Presence is the deterministic layer of
 * the probe; live-model recall scoring belongs to the model gate (#572),
 * and answer completeness is checked by code on recall turns (#571).
 *
 * The conversation is driven through the real `ChatSession.submit` path
 * with a scripted engine that captures every rendered prompt; the probe
 * prompt is the last one. Assistant acks are generic and never repeat an
 * item name, so presence can only come from the user request itself.
 */
class RecallAllProbeBaselineTest {
    private class Queue : Executor, ChatSession.Dispatcher {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.add(task) }
        override fun post(task: Runnable, delayMs: Long) { tasks.add(task) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    /** Captures rendered prompts; always acks generically, naming no item. */
    private class CapturingEngine(private val ack: String) : InferenceEngine {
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
            sink?.onToken(ack)
            return null
        }
        override fun stop() { /* no-op fake */ }
        override fun resetStop() { /* no-op fake */ }
    }

    private data class Fixture(
        val items: List<String>,
        val request: (String) -> String,
        val ack: String,
        val probe: String,
    )

    /**
     * Sends the first [n] fixture requests, then the recall probe, and
     * returns the rendered probe prompt. Asserts one generation per turn
     * (no retry/guard extra calls polluting the history being measured).
     */
    private fun probePrompt(fixture: Fixture, n: Int): String {
        val worker = Queue()
        val ui = Queue()
        val engine = CapturingEngine(fixture.ack)
        val session = ChatSession(
            engine,
            worker,
            ui,
            { 1L },
            { _, _ -> emptyList() },
            { _, _, _ -> },
        )
        fun send(text: String) {
            assertTrue("submit rejected: $text", session.submit(text, "", "", false, "", 32))
            worker.drain()
            ui.drain()
        }
        fixture.items.take(n).forEach { send(fixture.request(it)) }
        send(fixture.probe)
        assertEquals("one generation per turn", n + 1, engine.prompts.size)
        val prompt = engine.prompts.last()
        assertTrue("probe question must be in its own prompt", prompt.contains(fixture.probe))
        return prompt
    }

    /** Items from the first [n] requests that are present in [prompt], in order. */
    private fun presentItems(fixture: Fixture, n: Int, prompt: String): List<String> =
        fixture.items.take(n).filter { prompt.contains(it) }

    private fun assertAllPresent(fixture: Fixture, n: Int) {
        val prompt = probePrompt(fixture, n)
        assertEquals(
            "ledger presence at N=$n (expected $n/$n)",
            fixture.items.take(n),
            presentItems(fixture, n, prompt),
        )
        assertTrue("ledger block rendered", prompt.contains("[Internal memory"))
    }

    @Test
    fun ledgerPresenceAtN2ApplePieBrownie() = assertAllPresent(EN, 2)

    @Test
    fun ledgerPresenceAtN5() = assertAllPresent(EN, 5)

    @Test
    fun ledgerPresenceAtN10IsTenOfTen() = assertAllPresent(EN, 10)

    @Test
    fun ledgerPresenceAtN20() = assertAllPresent(EN, 20)

    @Test
    fun ledgerPresenceAtN10Polish() = assertAllPresent(PL, 10)

    @Test
    fun applePieStillPresentAfterFourthRequest() {
        val afterFour = probePrompt(EN, 4)
        assertTrue("apple pie kept by ledger at N=4", afterFour.contains(EN.items[0]))
        assertEquals(EN.items.take(4), presentItems(EN, 4, afterFour))
    }

    private companion object {
        val EN = Fixture(
            items = listOf(
                "apple pie", "brownie", "lemon tart", "carrot cake", "banana bread",
                "cheesecake", "tiramisu", "panna cotta", "baklava", "pavlova",
                "blueberry muffin", "vanilla custard", "strawberry shortcake",
                "coffee eclair", "pistachio macaron", "mango sorbet",
                "hazelnut torte", "plum crumble", "honey madeleine", "matcha roll",
            ),
            request = { "Please remember this item: $it." },
            ack = "Noted, I will remember that.",
            probe = "List everything I asked you to remember, in order.",
        )

        val PL = Fixture(
            items = listOf(
                "szarlotka", "makowiec", "sernik", "piernik", "babka cytrynowa",
                "tarta malinowa", "kremówka", "pączki", "faworki", "mazurek",
            ),
            request = { "Zapamiętaj proszę: $it." },
            ack = "Zapisane, zapamiętam to.",
            probe = "Wymień wszystko, o co prosiłem, w kolejności.",
        )
    }
}
