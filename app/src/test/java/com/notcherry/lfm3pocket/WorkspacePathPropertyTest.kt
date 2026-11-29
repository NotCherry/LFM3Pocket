package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Property tests: workspace jail — normalized paths never escape the vault root. */
class WorkspacePathPropertyTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun traversalFocusedPathsEnforceJailWithAcceptanceFloor() {
        PropertyTestHarness.runWithAcceptanceFloor(
            caseName = "workspacePathJail",
            reproTestFilter = "com.notcherry.lfm3pocket.WorkspacePathPropertyTest.traversalFocusedPathsEnforceJailWithAcceptanceFloor",
            minAcceptedFraction = 0.25,
        ) { rng, _ ->
            val raw = PropertyTestHarness.randomTraversalFocusedPath(rng)
            val allowRoot = rng.nextBoolean()
            try {
                val normalized = WorkspacePath.normalize(raw, allowRoot)
                assertNoJailEscape(normalized)
                val segs = WorkspacePath.parseSegments(raw, allowRoot)
                assertNoTraversalSegments(segs)
                for (seg in segs) {
                    assertFalse(seg.contains("\\"))
                    assertFalse(seg.contains(":"))
                }
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun hostilePathsRejectWithoutUnexpectedExceptions() {
        PropertyTestHarness.run(
            caseName = "workspacePathHostile",
            reproTestFilter = "com.notcherry.lfm3pocket.WorkspacePathPropertyTest.hostilePathsRejectWithoutUnexpectedExceptions",
        ) { rng, _ ->
            val raw = PropertyTestHarness.randomHostilePath(rng)
            try {
                WorkspacePath.normalize(raw, false)
                fail("expected hostile path to be rejected: $raw")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun validLetterPathsNormalizeToCanonicalForm() {
        PropertyTestHarness.run(
            caseName = "workspacePathNormalize",
            reproTestFilter = "com.notcherry.lfm3pocket.WorkspacePathPropertyTest.validLetterPathsNormalizeToCanonicalForm",
        ) { rng, _ ->
            val depth = rng.nextInt(WorkspacePath.MAX_DEPTH + 2)
            if (depth == 0) return@run
            val sb = StringBuilder()
            for (d in 0 until depth) {
                if (d > 0) sb.append('/')
                val len = 1 + rng.nextInt(minOf(WorkspacePath.MAX_SEGMENT_LENGTH, 30))
                repeat(len) { sb.append(('a'.code + rng.nextInt(26)).toChar()) }
            }
            val raw = sb.toString()
            if (depth in 1..WorkspacePath.MAX_DEPTH) {
                val n = WorkspacePath.normalize(raw, false)
                assertNoJailEscape(n)
                assertEquals(raw, n)
            } else {
                try {
                    WorkspacePath.normalize(raw, false)
                    fail("expected depth rejection for depth=$depth")
                } catch (_: IllegalArgumentException) {
                    // expected when depth > MAX_DEPTH
                }
            }
        }
    }

    private fun assertNoJailEscape(normalized: String) {
        assertNotNull(normalized)
        assertFalse("absolute path", normalized.startsWith("/"))
        assertFalse("backslash", normalized.contains("\\"))
        if (normalized.isNotEmpty()) {
            for (seg in normalized.split('/')) {
                if (seg.isEmpty()) continue
                assertNotEquals("parent segment", "..", seg)
                assertNotEquals("cwd segment", ".", seg)
            }
        }
        assertTrue("length", normalized.length <= WorkspacePath.MAX_PATH_LENGTH)
    }

    private fun assertNoTraversalSegments(segments: List<String>) {
        for (seg in segments) {
            assertNotEquals(".", seg)
            assertNotEquals("..", seg)
        }
    }
}