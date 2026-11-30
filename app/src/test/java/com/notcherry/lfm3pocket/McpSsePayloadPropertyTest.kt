package com.notcherry.lfm3pocket

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Property tests for the incremental [McpClient.readSseUntilResponse] trust-boundary parser. */
class McpSsePayloadPropertyTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun readSseNeverThrowsAndOnlyReturnsMatchingClientResponses() {
        PropertyTestHarness.run(
            caseName = "sseReadSafety",
            reproTestFilter = "com.notcherry.lfm3pocket.McpSsePayloadPropertyTest.readSseNeverThrowsAndOnlyReturnsMatchingClientResponses",
        ) { rng, _ ->
            val sample = PropertyTestHarness.randomSingleLineSse(rng)
            val expectedId = (rng.nextInt(5) + 1).toLong()
            val result = try {
                McpClient.readSseUntilResponse(
                    ByteArrayInputStream(sample.body.toByteArray(StandardCharsets.UTF_8)),
                    expectedId,
                    512 * 1024,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(10),
                    null,
                )
            } catch (bad: Throwable) {
                fail("readSseUntilResponse threw ${bad.javaClass.simpleName}: ${bad.message}")
                return@run
            }
            val rpc = result.responseJson
            if (rpc != null) {
                assertTrue("returned message must be a JSON-RPC response", McpClient.isClientJsonRpcResponse(rpc))
                assertTrue(
                    "returned response id must match expectedId",
                    McpClient.jsonRpcIdMatchesClientRequest(rpc["id"], expectedId),
                )
            }
            val eventId = result.lastEventId
            if (eventId != null) {
                assertTrue("lastEventId must not contain control chars", eventId.none { it.code < 0x20 || it.code == 0x7f })
            }
            assertTrue("retryMs must be bounded", result.retryMs in 0L..8_000L)
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun interleavedNoiseAndServerRequestsNeverHijackMatchingResponse() {
        PropertyTestHarness.run(
            caseName = "sseInterleavedResponse",
            reproTestFilter = "com.notcherry.lfm3pocket.McpSsePayloadPropertyTest.interleavedNoiseAndServerRequestsNeverHijackMatchingResponse",
        ) { rng, _ ->
            val expectedId = (rng.nextInt(10_000) + 1).toLong()
            val eol = if (rng.nextBoolean()) "\r\n" else "\n"
            val eventId = "evt-${rng.nextInt(1000)}"
            val noise = PropertyTestHarness.randomText(rng, 40).replace(Regex("[\\r\\n]+"), " ")
            val sse = buildString {
                append(": keep-alive comment").append(eol)
                append("event: message").append(eol)
                append("id: ").append(eventId).append(eol)
                append("data: ").append(noise).append(eol)
                append(eol)
                // Server-initiated request reusing the same numeric id must never be mistaken for a response.
                append("data: {\"jsonrpc\":\"2.0\",\"id\":").append(expectedId).append(",\"method\":\"ping\"}").append(eol)
                append(eol)
                if (rng.nextBoolean()) {
                    append("data: {").append(eol)
                    append("data: \"jsonrpc\":\"2.0\",").append(eol)
                    append("data: \"id\":").append(expectedId).append(",").append(eol)
                    append("data: \"result\":{\"ok\":true}").append(eol)
                    append("data: }").append(eol)
                } else {
                    append("data: {\"jsonrpc\":\"2.0\",\"id\":").append(expectedId).append(",\"result\":{\"ok\":true}}").append(eol)
                }
                append(eol)
            }
            val result = McpClient.readSseUntilResponse(
                ByteArrayInputStream(sse.toByteArray(StandardCharsets.UTF_8)),
                expectedId,
                512 * 1024,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(10),
                null,
            )
            val rpc = result.responseJson
            assertNotNull("expected matching JSON-RPC response", rpc)
            assertFalse("response must not have method field", rpc!!.containsKey("method"))
            assertTrue("response must contain result", rpc.containsKey("result"))
            assertEquals(eventId, result.lastEventId)
        }
    }
}