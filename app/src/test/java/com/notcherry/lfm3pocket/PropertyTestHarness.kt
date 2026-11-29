package com.notcherry.lfm3pocket

import java.util.Random
import kotlin.math.min

/**
 * Lightweight dependency-free property test runner for JUnit 4.
 *
 * Forwarded from Gradle (see `app/build.gradle`): `-Phanami.propertyTest.iterations`,
 * `-Phanami.propertyTest.seed`, and `-Phanami.propertyTest.seed.<caseName>`.
 */
object PropertyTestHarness {
    const val ITERATIONS_PROPERTY = "hanami.propertyTest.iterations"
    const val SEED_PROPERTY = "hanami.propertyTest.seed"
    const val DEFAULT_ITERATIONS = 200
    const val DEFAULT_GLOBAL_SEED = 0x4E6F746368657279L // stable local default ("Notcherry"-ish)

    fun iterations(): Int {
        val fromSys = System.getProperty(ITERATIONS_PROPERTY)?.trim()
        if (!fromSys.isNullOrEmpty()) {
            return maxOf(1, parseIntProperty(ITERATIONS_PROPERTY, fromSys))
        }
        return DEFAULT_ITERATIONS
    }

    fun globalSeed(): Long {
        val fromSys = System.getProperty(SEED_PROPERTY)?.trim()
        if (!fromSys.isNullOrEmpty()) return parseLongProperty(SEED_PROPERTY, fromSys)
        return DEFAULT_GLOBAL_SEED
    }

    fun effectiveSeed(caseName: String): Long {
        val key = "$SEED_PROPERTY.$caseName"
        val perCase = System.getProperty(key)?.trim()
        if (!perCase.isNullOrEmpty()) return parseLongProperty(key, perCase)
        return globalSeed() xor caseName.hashCode().toLong()
    }

    private fun parseIntProperty(property: String, raw: String): Int {
        try {
            return raw.toInt()
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("Invalid $property: not an integer: $raw", e)
        }
    }

    private fun parseLongProperty(property: String, raw: String): Long {
        try {
            return raw.toLong()
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("Invalid $property: not a long: $raw", e)
        }
    }

    fun run(caseName: String, reproTestFilter: String, body: (Random, Int) -> Unit) {
        runNamed(caseName, effectiveSeed(caseName), reproTestFilter, body)
    }

    /**
     * Runs [body]; it should return true when the input was accepted (happy path exercised).
     * Fails if the accepted fraction drops below [minAcceptedFraction] (guards silent empty tests).
     */
    fun runWithAcceptanceFloor(
        caseName: String,
        reproTestFilter: String,
        minAcceptedFraction: Double,
        body: (Random, Int) -> Boolean,
    ) {
        val seed = effectiveSeed(caseName)
        val rng = Random(seed)
        val n = iterations()
        var accepted = 0
        for (i in 0 until n) {
            try {
                if (body(rng, i)) accepted++
            } catch (t: Throwable) {
                throw failure(caseName, seed, n, i, reproTestFilter, t)
            }
        }
        val rate = accepted.toDouble() / n
        if (rate < minAcceptedFraction) {
            throw AssertionError(
                buildString {
                    append("Property [$caseName] accepted only ${"%.1f".format(rate * 100)}% ($accepted/$n); ")
                    append("need >= ${"%.1f".format(minAcceptedFraction * 100)}%. seed=$seed\n")
                    append(reproCommand(caseName, seed, n, reproTestFilter))
                },
            )
        }
    }

    fun runNamed(caseName: String, seed: Long, reproTestFilter: String, body: (Random, Int) -> Unit) {
        val rng = Random(seed)
        val n = iterations()
        for (i in 0 until n) {
            try {
                body(rng, i)
            } catch (t: Throwable) {
                throw failure(caseName, seed, n, i, reproTestFilter, t)
            }
        }
    }

    private fun failure(
        caseName: String,
        seed: Long,
        iterations: Int,
        failingIndex: Int,
        reproTestFilter: String,
        t: Throwable,
    ): AssertionError {
        val repro = reproCommand(caseName, seed, iterations, reproTestFilter)
        val msg = buildString {
            append("Property [$caseName] failed at iteration ").append(failingIndex)
            append(" (effectiveSeed=").append(seed)
            append(", globalSeed=").append(globalSeed())
            append(", iterations=").append(iterations).append("): ")
            append(t.message).append("\n").append(repro)
        }
        return if (t is AssertionError) AssertionError(msg, t) else AssertionError("$msg (${t.javaClass.simpleName})", t)
    }

    private fun reproCommand(caseName: String, seed: Long, iterations: Int, reproTestFilter: String): String =
        buildString {
            append("Re-run: gradle :app:testSmokeDebugUnitTest -Phanami.skipNative=true ")
            append("-Phanami.propertyTest.iterations=").append(iterations).append(' ')
            append("-Phanami.propertyTest.seed.").append(caseName).append('=').append(seed).append(' ')
            append("--tests '").append(reproTestFilter).append('\'')
        }

    fun randomText(rng: Random, maxLen: Int): String {
        val len = rng.nextInt(maxLen + 1)
        return buildString(len) {
            repeat(len) {
                when (rng.nextInt(100)) {
                    in 0..39 -> append(('a'.code + rng.nextInt(26)).toChar())
                    in 40..54 -> append(('0'.code + rng.nextInt(10)).toChar())
                    in 55..69 -> append((0x20 + rng.nextInt(95)).toChar())
                    in 70..84 -> appendValidCodePoint(rng)
                    else -> append(if (rng.nextBoolean()) '\n' else '\t')
                }
            }
        }
    }

    private fun StringBuilder.appendValidCodePoint(rng: Random) {
        val cp = when (rng.nextInt(6)) {
            0 -> rng.nextInt(0x60) + 0x20 // printable ASCII (no C0 controls)
            1 -> 0x00E9 // é
            2 -> 0x3042 // あ
            3 -> 0x1F600 // 😀
            else -> rng.nextInt(0xD7FF - 0x80) + 0x80
        }
        appendCodePoint(cp)
    }

    /** Mostly-valid paths with traversal-focused mutations (high accept rate). */
    fun randomTraversalFocusedPath(rng: Random): String {
        val depth = 1 + rng.nextInt(WorkspacePath.MAX_DEPTH)
        val base = List(depth) { randomValidSegmentName(rng) }.joinToString("/")
        return when (rng.nextInt(10)) {
            in 0..5 -> base // mostly accepted — jail assertions must actually run
            6 -> "../$base"
            7 -> "/$base"
            8 -> "$base//${randomValidSegmentName(rng)}" // duplicate slash (accepted)
            9 -> "$base/${randomValidSegmentName(rng)}/.." // traversal segment
            else -> base
        }
    }

    /** Hostile paths: one intentional policy violation per sample (expects rejection). */
    fun randomHostilePath(rng: Random): String {
        val base = randomValidSegmentName(rng) + "/" + randomValidSegmentName(rng)
        return when (rng.nextInt(8)) {
            0 -> "../$base"
            1 -> "/$base"
            2 -> base.replace('/', '\\')
            3 -> "vol:${randomValidSegmentName(rng)}"
            4 -> base + "/\u0000evil"
            5 -> "." 
            6 -> ".."
            else -> "a/${".".repeat(WorkspacePath.MAX_SEGMENT_LENGTH + 1)}/b"
        }
    }

    private fun randomValidSegmentName(rng: Random): String {
        val len = 1 + rng.nextInt(min(30, WorkspacePath.MAX_SEGMENT_LENGTH))
        return buildString(len) {
            repeat(len) {
                when (rng.nextInt(6)) {
                    0, 1 -> append(('a'.code + rng.nextInt(26)).toChar())
                    2 -> append(('0'.code + rng.nextInt(10)).toChar())
                    3 -> append('-')
                    4 -> append('\u00e9')
                    else -> append('\u3042')
                }
            }
        }
    }

    fun randomJsonLike(rng: Random, maxLen: Int, maxDepth: Int = 5): String {
        var out = randomJsonValue(rng, 0, maxDepth)
        if (out.length > maxLen) out = out.substring(0, maxLen)
        if (rng.nextInt(5) == 0) out += randomText(rng, 20)
        return if (out.length > maxLen) out.substring(0, maxLen) else out
    }

    /** Adversarial / boundary inputs mixed with small valid JSON (length, depth, truncation). */
    fun randomStrictToolJsonCandidate(rng: Random, maxLen: Int): String {
        return when (rng.nextInt(14)) {
            0 -> "[".repeat(200 + rng.nextInt(400)) // deep open arrays (truncated)
            1 -> buildString { repeat(4000 + rng.nextInt(6000)) { append('a') } }.let { "\"$it\"" }
            2 -> (1.0e100 * rng.nextDouble()).toString()
            3 -> randomJsonLike(rng, maxLen, maxDepth = 1) + randomText(rng, 8)
            4 -> duplicateKeyObject(rng)
            5 -> randomJsonLike(rng, maxLen, maxDepth = 8)
            else -> randomJsonLike(rng, maxLen, maxDepth = 4)
        }.let { if (it.length > maxLen * 2) it.substring(0, maxLen * 2) else it }
    }

    private fun duplicateKeyObject(rng: Random): String {
        val k = "k" + rng.nextInt(3)
        return """{"$k":1,"$k":2}"""
    }

    private fun randomJsonValue(rng: Random, depth: Int, maxDepth: Int): String {
        if (depth > maxDepth) return "\"x\""
        return when (rng.nextInt(12)) {
            0 -> "null"
            1 -> if (rng.nextBoolean()) "true" else "false"
            2 -> randomJsonNumber(rng)
            3 -> randomJsonStringLiteral(rng)
            4 -> {
                val n = rng.nextInt(4)
                buildString {
                    append('[')
                    repeat(n) { i ->
                        if (i > 0) append(',')
                        append(randomJsonValue(rng, depth + 1, maxDepth))
                    }
                    append(']')
                }
            }
            else -> {
                val n = rng.nextInt(4)
                buildString {
                    append('{')
                    repeat(n) { i ->
                        if (i > 0) append(',')
                        append("\"k$i\":")
                        append(randomJsonValue(rng, depth + 1, maxDepth))
                    }
                    append('}')
                }
            }
        }
    }

    private fun randomJsonNumber(rng: Random): String {
        return when (rng.nextInt(5)) {
            0 -> (rng.nextLong()).toString()
            1 -> "${rng.nextInt(999)}.${rng.nextInt(9999)}"
            2 -> "${rng.nextInt(99)}e${if (rng.nextBoolean()) "+" else "-"}${rng.nextInt(120)}"
            3 -> "-0.000${rng.nextInt(9999)}"
            else -> "1e309"
        }
    }

    private fun randomJsonStringLiteral(rng: Random): String {
        return when (rng.nextInt(10)) {
            // Raw JSON source (do not pass through escapeForJsonSource — avoids double-escaping).
            1 -> "\"\\u0000\\u0041\\uD800\\uDC00\""
            2 -> "\"\\b\\f\\n\\r\\t\""
            4 -> "\"\\uD800\"" // lone surrogate via JSON escape (StrictToolJson must reject decoded string)
            5 -> "\"\\u12\"" // incomplete \\u hex — must reject
            3 -> buildString {
                append('"')
                append('\uD800') // lone high surrogate as literal UTF-16 in the JSON token
                append('"')
            }
            0 -> {
                val inner = buildString { repeat(rng.nextInt(200)) { appendCodePoint(validCodePointForJson(rng)) } }
                "\"${escapeForJsonSource(inner, rng)}\""
            }
            6 -> "\"${escapeForJsonSource(randomText(rng, 60), rng)}\""
            else -> "\"${escapeForJsonSource("plain", rng)}\""
        }
    }

    private fun validCodePointForJson(rng: Random): Int = when (rng.nextInt(6)) {
        0 -> rng.nextInt(0x60) + 0x20
        1 -> 0x00E9
        2 -> 0x3042
        3 -> 0x1F600
        else -> rng.nextInt(0xD7FF - 0x80) + 0x80
    }

    private fun escapeForJsonSource(s: String, rng: Random): String {
        return buildString {
            for (ch in s) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> if (rng.nextBoolean()) append("\\b") else append('\b')
                    '\u000c' -> if (rng.nextBoolean()) append("\\f") else append('\u000c')
                    '\n' -> if (rng.nextBoolean()) append("\\n") else append('\n')
                    '\r' -> if (rng.nextBoolean()) append("\\r") else append('\r')
                    '\t' -> if (rng.nextBoolean()) append("\\t") else append('\t')
                    else -> {
                        if (ch.code < 0x20 || (ch.code in 0x7f..0x9f)) {
                            append(String.format("\\u%04x", ch.code))
                        } else {
                            append(ch)
                        }
                    }
                }
            }
        }
    }

    /** Single-line SSE only (multi-line `data:` continuation is out of scope; see PR #350). */
    data class SseSample(val body: String, val expectedJsonPayload: String)

    fun randomSingleLineSse(rng: Random): SseSample {
        val lines = rng.nextInt(10) + 1
        var lastGood = ""
        val sb = StringBuilder()
        repeat(lines) {
            when (rng.nextInt(4)) {
                0 -> sb.append("event: message\n")
                1 -> {
                    // Single physical line only (no embedded newlines — multi-line `data:` is out of scope).
                    val data = randomJsonLike(rng, 180).replace(Regex("[\\r\\n]+"), " ").trim()
                    sb.append("data: ").append(data).append('\n')
                    if (data.startsWith("{") && data.endsWith("}")) lastGood = data
                }
                2 -> sb.append("id: ").append(rng.nextInt(100)).append('\n')
                else -> sb.append('\n')
            }
        }
        return SseSample(sb.toString(), lastGood)
    }
}