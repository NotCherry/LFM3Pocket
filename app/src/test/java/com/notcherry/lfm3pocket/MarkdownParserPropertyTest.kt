@file:Suppress("MaxLineLength", "ReturnCount") // Seeded property test helper.

package com.notcherry.lfm3pocket

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Property tests: MarkdownParser never throws; plain text preserves literal characters in order. */
class MarkdownParserPropertyTest {
    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun parseNeverThrows() {
        PropertyTestHarness.run(
            caseName = "markdownNeverThrows",
            reproTestFilter = "com.notcherry.lfm3pocket.MarkdownParserPropertyTest.parseNeverThrows",
        ) { rng: Random, _: Int ->
            val source = PropertyTestHarness.randomText(rng, 800)
            MarkdownParser.plainText(MarkdownParser.parse(source))
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun streamingAndDelimiterStressNeverThrows() {
        val alphabet = "*_~`[]()|>#$\\\n-+=:;<>{}^!a1 "
        PropertyTestHarness.run(
            caseName = "markdownStreamingStress",
            reproTestFilter = "com.notcherry.lfm3pocket.MarkdownParserPropertyTest.streamingAndDelimiterStressNeverThrows",
        ) { rng: Random, _: Int ->
            val len = rng.nextInt(400)
            val sb = StringBuilder(len)
            for (i in 0 until len) sb.append(alphabet[rng.nextInt(alphabet.length)])
            val source = sb.toString()
            MarkdownParser.plainText(MarkdownParser.parse(source, streaming = true))
            MarkdownParser.plainText(MarkdownParser.parse(source, streaming = false))
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun plainAlphanumericInputPreservesOrder() {
        PropertyTestHarness.run(
            caseName = "markdownPlainOrder",
            reproTestFilter = "com.notcherry.lfm3pocket.MarkdownParserPropertyTest.plainAlphanumericInputPreservesOrder",
        ) { rng: Random, _: Int ->
            val len = rng.nextInt(120)
            val sb = StringBuilder(len)
            for (i in 0 until len) {
                val c =
                    when (rng.nextInt(3)) {
                        0 -> ('a'.code + rng.nextInt(26)).toChar()
                        1 -> ('A'.code + rng.nextInt(26)).toChar()
                        else -> ('0'.code + rng.nextInt(10)).toChar()
                    }
                sb.append(c)
            }
            val source = sb.toString()
            val plain = MarkdownParser.plainText(MarkdownParser.parse(source))
            assertTrue("plain text must contain full alphanumeric source in order", plain.contains(source))
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun metacharacterFreeInputPreservesPlainText() {
        PropertyTestHarness.run(
            caseName = "markdownMetaFree",
            reproTestFilter = "com.notcherry.lfm3pocket.MarkdownParserPropertyTest.metacharacterFreeInputPreservesPlainText",
        ) { rng: Random, _: Int ->
            val len = rng.nextInt(200)
            val sb = StringBuilder(len)
            val safe = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 .,!?'\n"
            for (i in 0 until len) sb.append(safe[rng.nextInt(safe.length)])
            val source = sb.toString()
            val plain = MarkdownParser.plainText(MarkdownParser.parse(source))
            assertTrue(subsequenceInOrder(stripWhitespace(source), stripWhitespace(plain)))
        }
    }

    private fun stripWhitespace(s: String) = s.filterNot { it.isWhitespace() }

    private fun subsequenceInOrder(
        needle: String,
        haystack: String,
    ): Boolean {
        if (needle.isEmpty()) return true
        var j = 0
        for (i in haystack.indices) {
            if (haystack[i] == needle[j]) {
                j++
                if (j == needle.length) return true
            }
        }
        return j == needle.length
    }
}
