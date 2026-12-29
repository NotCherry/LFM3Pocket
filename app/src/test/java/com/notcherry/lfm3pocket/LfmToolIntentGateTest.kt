package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.LfmToolCatalog.Capabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Precision tests for [LfmToolIntentGate] (EN + PL true positives, coding/concept false positives)
 * plus sticky `toolModeEngaged` reset and [ThinkingSanitizer] edge cases.
 */
class LfmToolIntentGateTest {
    private val offline = Capabilities.offlineDefaults()
    private val workspace = Capabilities(false, false, false, false, "", false, true, "Documents")

    @Test
    fun codingAndConceptualPromptsStayInFastChatOfflineAndWithWorkspace() {
        val falsePositives = listOf(
            "Explain how the JavaScript event loop works with a short code example.",
            "Write a Python function to convert Celsius to Fahrenheit and calculate boiling point.",
            "Napisz krótki skrypt bash do zmiany nazw plików w folderze i wytłumacz jak działa.",
            "What is a design document in software engineering?",
            "How does Wi-Fi work?",
            "How does Bluetooth work?",
            "What is a file system?",
            "Explain what a REST API tool does.",
            "What is an AI agent?",
            "Define CPU schedule in operating systems.",
            "What is a meeting agenda?",
            "Explain how speculative decoding works.",
        )
        for (prompt in falsePositives) {
            assertFalse("offline false positive: $prompt", LfmToolCatalog.shouldEngageToolMode(prompt, false, offline))
            assertFalse(
                "workspace false positive: $prompt",
                LfmToolCatalog.shouldEngageToolMode(prompt, false, workspace),
            )
        }
    }

    @Test
    fun genuineDeviceCalendarMathAndPersonalPromptsEngageToolMode() {
        val offlinePositives = listOf(
            "What time is it?",
            "calculate 137 * 29 + 41",
            "convert 100 celsius to fahrenheit",
            "convert 5 miles to km",
            "set a timer for 5 minutes",
            "Ustaw minutnik na 5 minut",
            "Schedule Dentist tomorrow at 15:00",
            "list my files",
            "search my notes",
            "Turn on flashlight",
            "włącz latarkę",
            "Open settings",
            "Turn off Wi-Fi",
            "Set volume to 50%",
            "What's the weather?",
            "Remind me to buy milk",
            "Add an event tomorrow at 9am",
            "Create a meeting tomorrow",
            "Kiedy jest moje spotkanie?",
            "Jakie masz narzędzia?",
            "What tools do you have?",
        )
        for (prompt in offlinePositives) {
            assertTrue("offline miss: $prompt", LfmToolCatalog.shouldEngageToolMode(prompt, false, offline))
        }
    }

    @Test
    fun personalWorkspaceActionsStillTriggerEvenWhenAskingForCodeOrInfo() {
        val workspacePositives = listOf(
            "list my files",
            "search my notes",
            "Read my todo.md",
            "Nie działa dostęp do plików",
            "Co jest w folderze Documents?",
            "Jaki jest kod projektu Hanami?",
            "What is my project code?",
            "Write a Python script to search my vault",
            "Napisz skrypt do zmiany nazw plików w moim folderze",
            "Explain todo.md",
            "Describe README.md",
            "Explain config.json",
            "Napisz przykład z mojego folderu",
            "Napisz przykład użycia moich plików",
            "Zrób zapytanie do kalendarza",
        )
        for (prompt in workspacePositives) {
            assertTrue("workspace miss: $prompt", LfmToolCatalog.shouldEngageToolMode(prompt, false, workspace))
        }
    }

    @Test
    fun conversationalRecallDoesNotTriggerVaultPersonalPreSearch() {
        val conversational = listOf(
            "What is my favorite color?",
            "What is my favorite number?",
            "What is my name?",
            "Who am I?",
            "Jaki jest mój ulubiony kolor?",
            "Jak mam na imię?",
        )
        for (prompt in conversational) {
            assertFalse(
                "conversational recall false positive: $prompt",
                LfmToolCatalog.isVaultPersonalQuestion(prompt, workspace),
            )
        }
        val vaultFacts = listOf(
            "What is my project code?",
            "What is my Wi-Fi password?",
            "What is my API key?",
            "Jaki jest kod projektu Hanami?",
            "Jaki jest mój klucz dostępu?",
            "What is in my notes?",
        )
        for (prompt in vaultFacts) {
            assertTrue(
                "vault fact miss: $prompt",
                LfmToolCatalog.isVaultPersonalQuestion(prompt, workspace),
            )
        }
    }

    @Test
    fun thinkingSanitizerHandlesStrayCloseAndToolMarkupInsideThink() {
        val strayClose = ThinkingSanitizer.clean("Wait let me check.</think>\nThe answer is 42.")
        assertEquals("The answer is 42.", strayClose.answer)
        assertEquals("Wait let me check.", strayClose.reasoning)

        val closeAtStart = ThinkingSanitizer.clean("</think>Direct reply")
        assertEquals("Direct reply", closeAtStart.answer)
        assertNull(closeAtStart.reasoning)

        val duplicateClose = ThinkingSanitizer.clean("Hello <think>thought</think></think> world")
        assertEquals("Hello  world", duplicateClose.answer)
        assertEquals("thought", duplicateClose.reasoning)

        val whitespaceOnly = ThinkingSanitizer.clean("<think>   \n\t  </think>Clean answer")
        assertEquals("Clean answer", whitespaceOnly.answer)
        assertNull(whitespaceOnly.reasoning)

        val toolCall = "<tool_call><function=set_timer><parameter=seconds>60</parameter></function></tool_call>"
        val toolInThink = ThinkingSanitizer.clean("<think>Maybe $toolCall</think>Done.")
        assertEquals("Done.", toolInThink.answer)
        assertEquals("Maybe", toolInThink.reasoning)

        val closeInFence = ThinkingSanitizer.clean("Here is the tag:\n```xml\n</think>\n```\nDone.")
        val expectedFenceAnswer = "Here is the tag:\n```xml\n\n```\nDone."
        assertEquals(expectedFenceAnswer, closeInFence.answer)
        assertNull(
            "stray </think> inside code fence must not swallow preceding prose",
            closeInFence.reasoning,
        )

        val closeInInlineTick = ThinkingSanitizer.clean("Use `</think>` to close reasoning.")
        assertNull(
            "stray </think> inside inline backticks must not swallow preceding prose",
            closeInInlineTick.reasoning,
        )
    }

    @Test
    fun toolModeResetsOnOfflineTopicSwitchAndStaysFastAfterward() {
        val worker = Queue()
        val ui = Queue()
        val prompts = mutableListOf<String>()
        val replies = ArrayDeque(
            listOf(
                "<tool_call><function=set_timer><parameter=seconds>300</parameter></function></tool_call>",
                "Sure, the event loop runs callbacks.",
                "Octopuses have three hearts.",
                "It is 12:00.",
                "Hey!",
            ),
        )
        val engine = object : InferenceEngine {
            override fun loadModel(modelPath: String?, projectorPath: String?): Long = 1L
            override fun unloadModel(handle: Long) = Unit
            override fun generate(
                handle: Long,
                prompt: String?,
                mediaPath: String?,
                maxTokens: Int,
                sink: InferenceEngine.TokenSink?,
            ): String? {
                prompts.add(prompt.orEmpty())
                sink?.onToken(replies.removeFirst())
                return null
            }
            override fun stop() = Unit
            override fun resetStop() = Unit
        }
        val session = ChatSession(engine, worker, ui, { 1L }, { _, _ -> emptyList() }, { _, _, _ -> })
        session.setToolHost(offlineHost())

        // Turn 1: actual tool proposal engages toolModeEngaged.
        assertTrue(session.submit("Set a timer for 5 minutes", "", "", false, "", 128))
        worker.drain(); ui.drain()
        assertTrue("turn 1 entered tool loop", prompts[0].contains("<tools>"))

        // Turn 2: switching to a coding/concept explanation exits and resets sticky tool mode.
        assertTrue(
            session.submit(
                "Explain how the JavaScript event loop works with a short code example.",
                "",
                "",
                false,
                "",
                128,
            ),
        )
        worker.drain(); ui.drain()
        assertFalse("coding/concept prompt must exit sticky tool mode", prompts[1].contains("<tools>"))

        // Turn 3: subsequent non-tool prompt stays in fast chat.
        assertTrue(session.submit("Tell me a fun fact", "", "", false, "", 128))
        worker.drain(); ui.drain()
        assertFalse("post-reset prompt must stay in fast chat", prompts[2].contains("<tools>"))

        // Turn 4: tool prompt re-engages tool mode.
        assertTrue(session.submit("What time is it?", "", "", false, "", 128))
        worker.drain(); ui.drain()
        assertTrue("turn 4 re-entered tool loop", prompts[3].contains("<tools>"))

        // Turn 5: offline casual greeting also exits and resets sticky tool mode.
        assertTrue(session.submit("hi", "", "", false, "", 128))
        worker.drain(); ui.drain()
        assertFalse("offline greeting must exit sticky tool mode", prompts[4].contains("<tools>"))
    }

    private fun offlineHost() = object : ChatSession.ToolHost {
        override fun capabilities(useSearch: Boolean, searxEndpoint: String?): Capabilities = offline
        override fun locale(): Locale = Locale.US
        override fun registry(): ToolRegistry = ToolRegistry()
        override fun canAutoExecute(request: ToolRegistry.Request?): Boolean = false
        override fun executeReadOnly(request: ToolRegistry.Request?): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(false, "UNUSED", "")
        override fun proposeTool(request: ToolRegistry.Request?) = Unit
    }

    private class Queue : Executor, ChatSession.Dispatcher {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        override fun post(work: Runnable, delayMs: Long) { tasks.add(work) }
        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }
}
