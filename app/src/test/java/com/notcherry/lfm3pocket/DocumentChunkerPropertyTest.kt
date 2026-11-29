package com.notcherry.lfm3pocket

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Property tests: chunk sizes bounded; non-whitespace content preserved across chunks. */
class DocumentChunkerPropertyTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun chunksRespectLimitsAndPreserveContent() {
        PropertyTestHarness.run(
            caseName = "documentChunker",
            reproTestFilter = "com.notcherry.lfm3pocket.DocumentChunkerPropertyTest.chunksRespectLimitsAndPreserveContent",
        ) { rng, _ ->
            val text = PropertyTestHarness.randomText(rng, 4000)
            val chunkLimit = 10 + rng.nextInt(450) // includes values below the 50-char clamp
            val effectiveChunkLimit = maxOf(50, chunkLimit)
            val totalLimit = maxOf(effectiveChunkLimit, chunkLimit + rng.nextInt(8000))
            val chunks = try {
                DocumentChunker.chunk(text, chunkLimit, totalLimit)
            } catch (bad: Throwable) {
                fail("DocumentChunker.chunk threw ${bad.javaClass.simpleName}")
                return@run
            }
            var sum = 0
            for (chunk in chunks) {
                assertTrue(
                    "chunk exceeds limit: len=${chunk.length} limit=$effectiveChunkLimit",
                    chunk.length <= effectiveChunkLimit,
                )
                sum += chunk.length
            }
            val normalized = normalizeInput(text, effectiveChunkLimit, totalLimit)
            assertTrue("total chunked chars exceed budget", sum <= normalized.length)
            if (normalized.isNotEmpty() && chunks.isNotEmpty()) {
                assertArrayEquals(
                    nonWhitespaceCodePoints(normalized),
                    nonWhitespaceCodePoints(chunks.joinToString("")),
                )
            }
        }
    }

    private fun normalizeInput(text: String, chunkLimit: Int, totalLimit: Int): String {
        val totalCap = maxOf(chunkLimit, totalLimit)
        var n = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (n.length > totalCap) {
            var cut = totalCap
            if (cut > 0 && Character.isHighSurrogate(n[cut - 1])) cut--
            n = n.substring(0, cut).trim()
        }
        return n
    }

    private fun nonWhitespaceCodePoints(s: String): IntArray {
        val out = ArrayList<Int>(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!Character.isWhitespace(cp)) out.add(cp)
            i += Character.charCount(cp)
        }
        return out.toIntArray()
    }
}