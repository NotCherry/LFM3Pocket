package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Random;

import org.junit.Test;

/** Property tests: workspace jail — normalized paths never escape the vault root. */
public final class WorkspacePathPropertyTest {

    @Test
    public void parseAndNormalizeOnlyThrowDocumentedOrSucceedInJail() {
        PropertyTestHarness.run("workspacePathJail", (Random rng, Integer i) -> {
            String raw = PropertyTestHarness.randomPathLike(rng, 600);
            boolean allowRoot = rng.nextBoolean();
            try {
                String normalized = WorkspacePath.normalize(raw, allowRoot);
                assertNoJailEscape(normalized);
                List<String> segs = WorkspacePath.parseSegments(raw, allowRoot);
                assertNoTraversalSegments(segs);
                for (String seg : segs) {
                    assertFalse(seg.contains("\\"));
                    assertFalse(seg.contains(":"));
                }
            } catch (IllegalArgumentException expected) {
                // rejected path
            }
        });
    }

    @Test
    public void successfulNormalizeNeverContainsTraversalMarkers() {
        PropertyTestHarness.run("workspacePathNormalize", (Random rng, Integer i) -> {
            StringBuilder sb = new StringBuilder();
            int depth = rng.nextInt(WorkspacePath.MAX_DEPTH + 2);
            for (int d = 0; d < depth; d++) {
                if (d > 0) sb.append('/');
                int len = 1 + rng.nextInt(Math.min(WorkspacePath.MAX_SEGMENT_LENGTH, 30));
                for (int c = 0; c < len; c++) {
                    sb.append((char) ('a' + rng.nextInt(26)));
                }
            }
            String raw = sb.toString();
            try {
                String n = WorkspacePath.normalize(raw, false);
                assertNoJailEscape(n);
            } catch (IllegalArgumentException e) {
                // depth or length limits
            }
        });
    }

    private static void assertNoJailEscape(String normalized) {
        assertNotNull(normalized);
        assertFalse("absolute path", normalized.startsWith("/"));
        assertFalse("backslash", normalized.contains("\\"));
        if (!normalized.isEmpty()) {
            for (String seg : normalized.split("/", -1)) {
                if (seg.isEmpty()) continue;
                assertNotEquals("parent segment", "..", seg);
                assertNotEquals("cwd segment", ".", seg);
            }
        }
        assertTrue("length", normalized.length() <= WorkspacePath.MAX_PATH_LENGTH);
    }

    private static void assertNoTraversalSegments(List<String> segments) {
        for (String seg : segments) {
            assertNotEquals(".", seg);
            assertNotEquals("..", seg);
        }
    }
}