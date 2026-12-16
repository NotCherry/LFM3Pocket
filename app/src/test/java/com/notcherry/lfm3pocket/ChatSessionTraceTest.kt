package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.HashMap

/**
 * Characterization tests for the pure trace/tool helpers extracted from
 * ChatSession into [ChatSessionTrace] (Kotlin-first batch 58). Expectations
 * pin the original Java behaviour, including merge precedence, raw-trace
 * budget boundaries, and Java trim/lowercase key normalization.
 */
class ChatSessionTraceTest {
    private fun toolCall(
        id: String?,
        toolName: String?,
        pending: Boolean = false,
        status: String? = null,
    ): ChatSnapshot.ToolCall =
        ChatSnapshot.ToolCall(
            id,
            toolName,
            "title",
            "summary",
            "{}",
            status,
            "",
            false,
            pending,
            false,
            0L,
        )

    private fun externalRequest(
        wireName: String,
        arguments: Map<String, Any?>,
    ): ToolRegistry.Request = ToolRegistry.ExternalToolRequest(wireName, null, arguments, false, false)

    // mergeToolCall

    @Test
    fun mergeAppendsToEmptyListOnlyWhenAppendIfMissing() {
        val call = toolCall("1", "calculator")
        val appended = mutableListOf<ChatSnapshot.ToolCall>()
        assertTrue(ChatSessionTrace.mergeToolCall(appended, call, true))
        assertEquals(listOf(call), appended)

        val untouched = mutableListOf<ChatSnapshot.ToolCall>()
        assertFalse(ChatSessionTrace.mergeToolCall(untouched, call, false))
        assertTrue(untouched.isEmpty())
    }

    @Test
    fun mergeReplacesByIdInPlaceEvenWhenExistingAlreadyResolved() {
        val first = toolCall("1", "calculator", status = "done")
        val second = toolCall("2", "set_timer", status = "done")
        val list = mutableListOf(first, second)
        val replacement = toolCall("1", "calculator", status = "declined")
        assertTrue(ChatSessionTrace.mergeToolCall(list, replacement, false))
        assertEquals(2, list.size)
        assertSame(replacement, list[0])
        assertSame(second, list[1])
    }

    @Test
    fun mergeEmptyCallIdDoesNotMatchEmptyExistingId() {
        val existing = toolCall("", "calculator")
        val list = mutableListOf(existing)
        val call = toolCall("", "calculator")
        assertFalse(ChatSessionTrace.mergeToolCall(list, call, false))
        assertEquals(listOf(existing), list)
    }

    @Test
    fun mergePendingRowMatchesByToolNameRegardlessOfId() {
        val pending = toolCall("old", "calculator", pending = true)
        val list = mutableListOf(pending)
        val resolved = toolCall("new", "calculator", status = "done")
        assertTrue(ChatSessionTrace.mergeToolCall(list, resolved, false))
        assertEquals(listOf(resolved), list)
    }

    @Test
    fun mergePendingRowOfAnotherToolDoesNotMatch() {
        val pending = toolCall("old", "set_timer", pending = true)
        val list = mutableListOf(pending)
        val call = toolCall("new", "calculator")
        assertFalse(ChatSessionTrace.mergeToolCall(list, call, false))
        assertEquals(listOf(pending), list)
        assertTrue(ChatSessionTrace.mergeToolCall(list, call, true))
        assertEquals(listOf(pending, call), list)
    }

    @Test
    fun mergeResolvedRowOfSameToolWithDifferentIdDoesNotMatch() {
        val resolved = toolCall("1", "calculator", status = "done")
        val list = mutableListOf(resolved)
        assertFalse(
            ChatSessionTrace.mergeToolCall(list, toolCall("2", "calculator"), false),
        )
        assertEquals(listOf(resolved), list)
    }

    @Test
    fun mergeReplacesOnlyTheLatestMatchingRow() {
        val firstPending = toolCall("1", "calculator", pending = true)
        val secondPending = toolCall("2", "calculator", pending = true)
        val list = mutableListOf(firstPending, secondPending)
        val resolved = toolCall("", "calculator", status = "done")
        assertTrue(ChatSessionTrace.mergeToolCall(list, resolved, false))
        assertSame(firstPending, list[0])
        assertSame(resolved, list[1])
    }

    @Test
    fun mergeLaterPendingRowWinsOverEarlierIdMatch() {
        // Reverse scan: the pending same-tool row is seen before the id match.
        val idMatch = toolCall("7", "set_timer", status = "done")
        val pending = toolCall("8", "calculator", pending = true)
        val list = mutableListOf(idMatch, pending)
        val call = toolCall("7", "calculator", status = "done")
        assertTrue(ChatSessionTrace.mergeToolCall(list, call, false))
        assertSame(idMatch, list[0])
        assertSame(call, list[1])
    }

    // appendToolTurn

    @Test
    fun appendToolTurnFormatsAssistantAndToolBlocksVerbatim() {
        val trace = StringBuilder()
        ChatSessionTrace.appendToolTurn(trace, "<tool_call>{}</tool_call>", "result")
        assertEquals(
            "<|im_start|>assistant\n<tool_call>{}</tool_call><|im_end|>\n" +
                "<|im_start|>tool\n<tool_response>\nresult\n</tool_response><|im_end|>\n",
            trace.toString(),
        )
    }

    @Test
    fun appendToolTurnNullsBecomeEmptyAndExistingContentIsKept() {
        val trace = StringBuilder("prefix")
        ChatSessionTrace.appendToolTurn(trace, null, null)
        ChatSessionTrace.appendToolTurn(trace, "call", "out")
        assertEquals(
            "prefix" +
                "<|im_start|>assistant\n<|im_end|>\n" +
                "<|im_start|>tool\n<tool_response>\n\n</tool_response><|im_end|>\n" +
                "<|im_start|>assistant\ncall<|im_end|>\n" +
                "<|im_start|>tool\n<tool_response>\nout\n</tool_response><|im_end|>\n",
            trace.toString(),
        )
    }

    // rawStepForKvTrace

    @Test
    fun rawTraceBudgetConstantsKeepOriginalValues() {
        assertEquals(1200, ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS)
        assertEquals(3600, ChatSessionTrace.MAX_RAW_TRACE_TOTAL_CHARS)
    }

    @Test
    fun rawStepFallsBackToCleanedWhenRawMissing() {
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace(null, "clean", ReasoningLevel.AUTO, 0),
        )
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace("", "clean", ReasoningLevel.AUTO, 0),
        )
        assertEquals("", ChatSessionTrace.rawStepForKvTrace(null, null, null, 0))
    }

    @Test
    fun rawStepFallsBackWhenRawContainsControlMarkers() {
        for (marker in listOf("<|im_start|>", "<__media__>", "<tool_response>", "</tool_response>")) {
            assertEquals(
                "clean",
                ChatSessionTrace.rawStepForKvTrace(
                    "before $marker after",
                    "clean",
                    ReasoningLevel.AUTO,
                    0,
                ),
            )
        }
    }

    @Test
    fun rawStepPreservesRawVerbatimWithReasoningPrefix() {
        val raw = "  <think>plan</think>\n<tool_call>{}</tool_call>  "
        assertEquals(
            raw,
            ChatSessionTrace.rawStepForKvTrace(raw, "clean", ReasoningLevel.AUTO, 0),
        )
        assertEquals(
            raw,
            ChatSessionTrace.rawStepForKvTrace(raw, "clean", null, 0),
        )
        assertEquals(
            "<think></think>$raw",
            ChatSessionTrace.rawStepForKvTrace(raw, "clean", ReasoningLevel.OFF, 0),
        )
        assertEquals(
            "<think>\n$raw",
            ChatSessionTrace.rawStepForKvTrace(raw, "clean", ReasoningLevel.LOW, 0),
        )
    }

    @Test
    fun rawStepStepCapBoundaryIsInclusive() {
        val atCap = "a".repeat(ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS)
        assertEquals(
            atCap,
            ChatSessionTrace.rawStepForKvTrace(atCap, "clean", ReasoningLevel.AUTO, 0),
        )
        val overCap = "a".repeat(ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS + 1)
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace(overCap, "clean", ReasoningLevel.AUTO, 0),
        )
        // The reasoning prefix counts towards the cap: "<think></think>" is 15 chars.
        val rawWithPrefixAtCap =
            "a".repeat(ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS - "<think></think>".length)
        assertEquals(
            "<think></think>$rawWithPrefixAtCap",
            ChatSessionTrace.rawStepForKvTrace(rawWithPrefixAtCap, "clean", ReasoningLevel.OFF, 0),
        )
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace(
                rawWithPrefixAtCap + "a",
                "clean",
                ReasoningLevel.OFF,
                0,
            ),
        )
    }

    @Test
    fun rawStepTotalCapBoundaryIsInclusive() {
        val step = "a".repeat(ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS)
        val existingAtCap =
            ChatSessionTrace.MAX_RAW_TRACE_TOTAL_CHARS - ChatSessionTrace.MAX_RAW_TRACE_STEP_CHARS
        assertEquals(
            step,
            ChatSessionTrace.rawStepForKvTrace(step, "clean", ReasoningLevel.AUTO, existingAtCap),
        )
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace(
                step,
                "clean",
                ReasoningLevel.AUTO,
                existingAtCap + 1,
            ),
        )
        assertEquals(
            "clean",
            ChatSessionTrace.rawStepForKvTrace(
                "x",
                "clean",
                ReasoningLevel.AUTO,
                ChatSessionTrace.MAX_RAW_TRACE_TOTAL_CHARS,
            ),
        )
    }

    // canonicalToolCallKey

    @Test
    fun canonicalKeyWithoutArgumentsIsWireNameOnly() {
        assertEquals(
            "calculator\u0000expression=2+2",
            ChatSessionTrace.canonicalToolCallKey(
                ToolRegistry.CalculatorRequest(mapOf("expression" to "2+2")),
            ),
        )
        assertEquals(
            "mcp.weather",
            ChatSessionTrace.canonicalToolCallKey(externalRequest("mcp.weather", emptyMap())),
        )
    }

    @Test
    fun canonicalKeySortsArgumentsAndIgnoresInsertionOrder() {
        val first =
            externalRequest(
                "tool",
                linkedMapOf("beta" to "2", "alpha" to "1", "gamma" to "3"),
            )
        val second =
            externalRequest(
                "tool",
                linkedMapOf("gamma" to "3", "alpha" to "1", "beta" to "2"),
            )
        val expected = "tool\u0000alpha=1\u0000beta=2\u0000gamma=3"
        assertEquals(expected, ChatSessionTrace.canonicalToolCallKey(first))
        assertEquals(expected, ChatSessionTrace.canonicalToolCallKey(second))
    }

    @Test
    fun canonicalKeyNormalizesKeyAndValueCaseAndJavaTrim() {
        val messy = externalRequest("tool", mapOf("  Query " to "  HeLLo World "))
        val tidy = externalRequest("tool", mapOf("query" to "hello world"))
        assertEquals(
            ChatSessionTrace.canonicalToolCallKey(tidy),
            ChatSessionTrace.canonicalToolCallKey(messy),
        )
        assertEquals("tool\u0000query=hello world", ChatSessionTrace.canonicalToolCallKey(messy))
    }

    @Test
    fun canonicalKeyJavaTrimKeepsNonBreakingSpaces() {
        // Java trim() only removes chars <= ' '; NBSP survives normalization.
        val request = externalRequest("tool", mapOf("\u00A0Query\u00A0" to "\u00A0Value\u00A0"))
        assertEquals(
            "tool\u0000\u00A0query\u00A0=\u00A0value\u00A0",
            ChatSessionTrace.canonicalToolCallKey(request),
        )
    }

    @Test
    fun canonicalKeyStringifiesValuesAndNullBecomesEmpty() {
        val request =
            externalRequest(
                "tool",
                linkedMapOf<String, Any?>(
                    "count" to 42,
                    "enabled" to true,
                    "missing" to null,
                    "ratio" to 2.5,
                ),
            )
        assertEquals(
            "tool\u0000count=42\u0000enabled=true\u0000missing=\u0000ratio=2.5",
            ChatSessionTrace.canonicalToolCallKey(request),
        )
    }

    @Test
    fun canonicalKeyLaterNormalizedCollisionWins() {
        val request =
            externalRequest(
                "tool",
                linkedMapOf("Query" to "first", " query " to "second"),
            )
        assertEquals(
            "tool\u0000query=second",
            ChatSessionTrace.canonicalToolCallKey(request),
        )
    }

    @Suppress("UNCHECKED_CAST") // Deliberately smuggle a Java null key past the Kotlin type.
    @Test
    fun canonicalKeySkipsNullKeys() {
        val arguments = HashMap<String?, Any?>()
        arguments[null] = "ignored"
        arguments["alpha"] = "1"
        val request = externalRequest("tool", arguments as Map<String, Any?>)
        assertEquals("tool\u0000alpha=1", ChatSessionTrace.canonicalToolCallKey(request))
    }

    @Test
    fun canonicalKeyDistinguishesWireNameAndValuesWithoutEscaping() {
        val a = externalRequest("tool_a", mapOf("expr" to "a=b"))
        val b = externalRequest("tool_b", mapOf("expr" to "a=b"))
        assertEquals("tool_a\u0000expr=a=b", ChatSessionTrace.canonicalToolCallKey(a))
        assertEquals("tool_b\u0000expr=a=b", ChatSessionTrace.canonicalToolCallKey(b))
    }
}
