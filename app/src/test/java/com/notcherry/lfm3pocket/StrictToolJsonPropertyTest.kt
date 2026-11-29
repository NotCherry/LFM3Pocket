package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** Property tests: StrictToolJson only throws IllegalArgumentException; valid values round-trip. */
class StrictToolJsonPropertyTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun randomBoundedInputNeverThrowsUnexpected() {
        PropertyTestHarness.run(
            caseName = "strictToolJsonExceptions",
            reproTestFilter = "com.notcherry.lfm3pocket.StrictToolJsonPropertyTest.randomBoundedInputNeverThrowsUnexpected",
        ) { rng, _ ->
            val json = PropertyTestHarness.randomStrictToolJsonCandidate(rng, 9000)
            val maxLen = 256 + rng.nextInt(8000)
            val depth = 2 + rng.nextInt(6)
            val items = 8 + rng.nextInt(128)
            try {
                StrictToolJson.parseBounded(json, maxLen, depth, items)
            } catch (_: IllegalArgumentException) {
                // documented failure mode
            } catch (bad: Throwable) {
                fail("Unexpected throw: ${bad.javaClass.name}")
            }
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun acceptedParseRoundTripsViaCompactJson() {
        PropertyTestHarness.run(
            caseName = "strictToolJsonRoundTrip",
            reproTestFilter = "com.notcherry.lfm3pocket.StrictToolJsonPropertyTest.acceptedParseRoundTripsViaCompactJson",
        ) { rng, _ ->
            val json = PropertyTestHarness.randomJsonLike(rng, 2000, maxDepth = 5)
            val first = try {
                StrictToolJson.parseBounded(json, 8192, 4, 64)
            } catch (_: IllegalArgumentException) {
                return@run
            }
            assertValueTree(first)
            val compact = McpClient.toCompactJson(first)
            val second = try {
                StrictToolJson.parseBounded(compact, 8192, 4, 64)
            } catch (e: IllegalArgumentException) {
                fail("Round-trip re-parse failed: $compact")
                return@run
            }
            assertStructurallyEqual(first, second)
        }
    }

    private fun assertValueTree(value: Any?) {
        when (value) {
            null, is Boolean, is Number, is String -> return
            is Map<*, *> -> value.values.forEach { assertValueTree(it) }
            is List<*> -> value.forEach { assertValueTree(it) }
            else -> fail("Unexpected parsed type: ${value.javaClass}")
        }
    }

    private fun assertStructurallyEqual(a: Any?, b: Any?) {
        when {
            a == null || b == null -> assertEquals(a, b)
            a is Number && b is Number -> assertEquals(a.toDouble(), (b as Number).toDouble(), 0.0)
            a is String || a is Boolean -> assertEquals(a, b)
            a is Map<*, *> && b is Map<*, *> -> {
                assertEquals(a.keys, b.keys)
                for (key in a.keys) assertStructurallyEqual(a[key], b[key])
            }
            a is List<*> && b is List<*> -> {
                assertEquals(a.size, b.size)
                for (i in a.indices) assertStructurallyEqual(a[i], b[i])
            }
            else -> fail("Mismatched types: ${a.javaClass} vs ${b.javaClass}")
        }
    }
}