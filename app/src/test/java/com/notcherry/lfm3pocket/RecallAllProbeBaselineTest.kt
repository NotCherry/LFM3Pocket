package com.notcherry.lfm3pocket

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #572 baseline probe (PR 1 of the context-ledger slicing): characterization
 * tests for recall-all presence in the rendered prompt on CURRENT code.
 *
 * These tests PASS today and pin the failure, they do not assert the fix.
 * Prompt assembly (`ChatSession.promptWithTools`) renders only the last
 * `PROMPT_HISTORY_WINDOW = 8` messages, and the probe question itself
 * occupies one slot, so with alternating user/assistant messages exactly
 * 3 earlier requests are ever present once N >= 4: presence plateaus at
 * 3/N (3/10 at N=10) and the first request (apple pie) is gone by the
 * 4th request. An item absent from the prompt cannot be recalled except
 * by guessing, so presence is the deterministic layer of the probe;
 * live-model recall scoring belongs to the model gate (deferred, #572).
 *
 * The conversation is driven through the real `ChatSession.submit` path
 * with a scripted engine that captures every rendered prompt; the probe
 * prompt is the last one. Assistant acks are generic and never repeat an
 * item name, so presence can only come from the user request itself.
 *
 * Ledger PR (#571): flip [BASELINE_PRESENT_INDICES] to every index
 * (`0 until n`) — the harness, fixtures, and scoring below stay as-is,
 * and the expected score becomes N/N at every N.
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

    private fun assertBaseline(fixture: Fixture, n: Int) {
        val prompt = probePrompt(fixture, n)
        val expected = BASELINE_PRESENT_INDICES.getValue(n).map { fixture.items[it] }
        assertEquals(
            "baseline presence at N=$n (expected ${expected.size}/$n)",
            expected,
            presentItems(fixture, n, prompt),
        )
    }

    @Test
    fun baselinePresenceAtN2ApplePieBrownie() = assertBaseline(EN, 2)

    @Test
    fun baselinePresenceAtN5PlateausAtThree() = assertBaseline(EN, 5)

    @Test
    fun baselinePresenceAtN10IsThreeOfTen() = assertBaseline(EN, 10)

    @Test
    fun baselinePresenceAtN20IsThreeOfTwenty() = assertBaseline(EN, 20)

    @Test
    fun baselinePresenceAtN10Polish() = assertBaseline(PL, 10)

    @Test
    fun applePiePresentAfterThreeRequestsButGoneByFourth() {
        val afterThree = probePrompt(EN, 3)
        assertTrue("apple pie still present at N=3", afterThree.contains(EN.items[0]))
        assertEquals(EN.items.take(3), presentItems(EN, 3, afterThree))

        val afterFour = probePrompt(EN, 4)
        assertFalse("apple pie evicted by the 4th request", afterFour.contains(EN.items[0]))
        assertEquals(EN.items.subList(1, 4), presentItems(EN, 4, afterFour))
    }

    private companion object {
        /**
         * Baseline (window-only) presence by request count N: indices of
         * the requested items still in the rendered probe prompt.
         * N=2: 2/2, N=5: 3/5, N=10: 3/10, N=20: 3/20 — the visible set is
         * always the last 3 requests once N >= 4. #571 flips this to all
         * indices; nothing else in this file needs to change.
         */
        val BASELINE_PRESENT_INDICES: Map<Int, List<Int>> = mapOf(
            2 to listOf(0, 1),
            5 to listOf(2, 3, 4),
            10 to listOf(7, 8, 9),
            20 to listOf(17, 18, 19),
        )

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
