package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Property tests for [McpClient.extractSseJsonPayload] (single-line `data:` lines only). */
class McpSsePayloadPropertyTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun extractSseNeverThrowsAndMatchesLastSingleLineDataPayload() {
        PropertyTestHarness.run(
            caseName = "sseExtractSafety",
            reproTestFilter = "com.notcherry.lfm3pocket.McpSsePayloadPropertyTest.extractSseNeverThrowsAndMatchesLastSingleLineDataPayload",
        ) { rng, _ ->
            val sample = PropertyTestHarness.randomSingleLineSse(rng)
            val payload = try {
                McpClient.extractSseJsonPayload(sample.body)
            } catch (bad: Throwable) {
                fail("extractSseJsonPayload threw ${bad.javaClass.simpleName}")
                return@run
            }
            assertEquals(sample.expectedJsonPayload, payload)
            if (payload.isNotEmpty()) {
                assertTrue("payload must look like JSON object", payload.startsWith("{") && payload.endsWith("}"))
            }
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun lastWellFormedSingleLineDataLineWins() {
        PropertyTestHarness.run(
            caseName = "sseLastDataLine",
            reproTestFilter = "com.notcherry.lfm3pocket.McpSsePayloadPropertyTest.lastWellFormedSingleLineDataLineWins",
        ) { rng, _ ->
            val good = """{"jsonrpc":"2.0","id":1,"result":{}}"""
            val noise = PropertyTestHarness.randomText(rng, 40)
            val sse = "event: message\r\n" +
                "data: $noise\r\n" +
                "data: $good\r\n" +
                "\r\n"
            assertEquals(good, McpClient.extractSseJsonPayload(sse))
        }
    }
}