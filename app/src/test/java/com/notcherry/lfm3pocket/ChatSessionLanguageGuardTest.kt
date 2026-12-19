package com.notcherry.lfm3pocket

import java.util.Locale
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #566 regression: a Polish UI must never get an English vault/document
 * answer. The language guard covers grounded turns (with citation
 * re-verification on the retry), and the deterministic not-found answer
 * comes from the host in the app language without a model retry.
 */
class ChatSessionLanguageGuardTest {
    private class Queue : Executor, ChatSession.Dispatcher {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.add(task) }
        override fun post(task: Runnable, delayMs: Long) { tasks.add(task) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private class ScriptedEngine(vararg replies: String) : InferenceEngine {
        private val queue = ArrayDeque(replies.toList())
        var calls = 0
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
            calls++
            prompts.add(prompt.orEmpty())
            if (queue.isNotEmpty()) sink?.onToken(queue.removeFirst())
            return null
        }
        override fun stop() { /* no-op fake */ }
        override fun resetStop() { /* no-op fake */ }
    }

    private fun polishHost(): ChatSession.ToolHost = object : ChatSession.ToolHost {
        override fun capabilities(
            useSearch: Boolean,
            searchEndpoint: String?,
        ): LfmToolCatalog.Capabilities =
            LfmToolCatalog.Capabilities(false, false, false, false, "", false, true, "Vault")
        override fun locale(): Locale = Locale.forLanguageTag("pl")
        override fun replyDirective(): String? = AppLanguage.replyDirective(null, "pl")
        override fun replyLanguageTag(): String? = AppLanguage.guardTag(null, "pl")
        override fun groundedNotFoundText(): String =
            "Nie znalazłem tego w Twoim vaulcie/PDF, więc nie zgaduję. " +
                "Spróbuj innych słów albo wskaż notatkę/stronę."
        override fun registry(): ToolRegistry = ToolRegistry()
        override fun canAutoExecute(request: ToolRegistry.Request): Boolean = false
        override fun executeReadOnly(
            request: ToolRegistry.Request,
        ): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(false, "UNUSED", "")
        override fun proposeTool(request: ToolRegistry.Request) { /* no-op fake */ }
    }

    private fun session(engine: ScriptedEngine, worker: Queue, ui: Queue): ChatSession {
        val session = ChatSession(
            engine,
            worker,
            ui,
            { 1L },
            { _, _ -> emptyList() },
            { _, _, _ -> },
        )
        session.setToolHost(polishHost())
        return session
    }

    @Test
    fun polishVaultPromptAnsweredInEnglishIsRetriedInPolish() {
        val worker = Queue()
        val ui = Queue()
        val engine = ScriptedEngine(
            "Sure! I can search your notes and read the content. Could you " +
                "please tell me what specific information you would like me " +
                "to find in your notes?",
            "Jasne, mogę przeszukać Twoje notatki. Powiedz mi, jakiej " +
                "informacji szukasz w swoim vaulcie.",
        )
        val session = session(engine, worker, ui)
        assertTrue(
            session.submit(
                "Przeszukaj mój vault i odpowiedz z cytatami z moich notatek:",
                "",
                "",
                false,
                "",
                128,
            ),
        )
        worker.drain()
        ui.drain()
        val answer = session.snapshot().turns.last().text
        assertTrue(answer, answer.contains("mogę przeszukać"))
        assertFalse(answer, answer.contains("Sure!"))
        assertEquals(2, engine.calls)
    }

    @Test
    fun groundedEnglishAnswerIsRetriedInPolishAndReverified() {
        val worker = Queue()
        val ui = Queue()
        val quote = "The train to Gdańsk costs 189 zł and leaves at 06:12."
        val engine = ScriptedEngine(
            "The train leaves early in the morning and it is not expensive.\n" +
                "[cite: trip.md] \"$quote\"",
            "Pociąg wyjeżdża wcześnie rano i nie jest drogi.\n" +
                "[cite: trip.md] \"$quote\"",
        )
        val session = session(engine, worker, ui)
        val doc = ChatSession.Attachment.document("trip.md", "# Trip\n$quote\n")
        assertTrue(
            session.submit(
                "O której wyjeżdża pociąg do Gdańska?",
                listOf(doc),
                false,
                "",
                128,
            ),
        )
        worker.drain()
        ui.drain()
        val answer = session.snapshot().turns.last().text
        assertTrue(answer, answer.contains("Pociąg wyjeżdża"))
        assertFalse(answer, answer.contains("The train leaves"))
        assertEquals(2, engine.calls)
        // The retry re-reads the retrieved fragment instead of guessing.
        assertTrue(engine.prompts.last().contains(quote))
    }

    @Test
    fun groundedNotFoundAnswerIsLocalizedWithoutModelRetry() {
        val worker = Queue()
        val ui = Queue()
        val engine = ScriptedEngine(
            "I could not find the project code in your notes, sorry about that.",
        )
        val session = session(engine, worker, ui)
        val doc = ChatSession.Attachment.document(
            "trip.md",
            "# Trip\nThe train to Gdańsk costs 189 zł and leaves at 06:12.\n",
        )
        assertTrue(
            session.submit(
                "Jaki jest kod projektu w moim vaulcie?",
                listOf(doc),
                false,
                "",
                128,
            ),
        )
        worker.drain()
        ui.drain()
        val answer = session.snapshot().turns.last().text
        assertTrue(answer, answer.startsWith("Nie znalazłem tego"))
        assertEquals(1, engine.calls)
    }
}
