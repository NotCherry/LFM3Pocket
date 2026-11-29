package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.Test;

/** Property tests: StrictToolJson only throws IllegalArgumentException; valid values round-trip. */
public final class StrictToolJsonPropertyTest {

    @Test
    public void randomBoundedInputNeverThrowsUnexpected() {
        PropertyTestHarness.run("strictToolJsonExceptions", (Random rng, Integer i) -> {
            String json = PropertyTestHarness.randomJsonLike(rng, 9000);
            int maxLen = 256 + rng.nextInt(8000);
            int depth = 2 + rng.nextInt(6);
            int items = 8 + rng.nextInt(128);
            try {
                StrictToolJson.parseBounded(json, maxLen, depth, items);
            } catch (IllegalArgumentException expected) {
                // documented failure mode
            } catch (Throwable bad) {
                fail("Unexpected throw: " + bad.getClass().getName());
            }
        });
    }

    @Test
    public void acceptedParseRoundTripsViaCompactJson() {
        PropertyTestHarness.run("strictToolJsonRoundTrip", (Random rng, Integer i) -> {
            String json = PropertyTestHarness.randomJsonLike(rng, 2000);
            Object first;
            try {
                first = StrictToolJson.parseBounded(json, 8192, 4, 64);
            } catch (IllegalArgumentException e) {
                return;
            }
            assertValueTree(first);
            String compact = McpClient.toCompactJson(first);
            Object second;
            try {
                second = StrictToolJson.parseBounded(compact, 8192, 4, 64);
            } catch (IllegalArgumentException e) {
                fail("Round-trip re-parse failed: " + compact);
                return;
            }
            assertStructurallyEqual(first, second);
        });
    }

    private static void assertValueTree(Object value) {
        if (value == null || value instanceof Boolean || value instanceof Number || value instanceof String) {
            return;
        }
        if (value instanceof Map) {
            for (Object v : ((Map<?, ?>) value).values()) assertValueTree(v);
            return;
        }
        if (value instanceof List) {
            for (Object v : (List<?>) value) assertValueTree(v);
            return;
        }
        fail("Unexpected parsed type: " + value.getClass());
    }

    private static void assertStructurallyEqual(Object a, Object b) {
        if (a == null || b == null) {
            assertEquals(a, b);
            return;
        }
        if (a instanceof Number && b instanceof Number) {
            assertEquals(((Number) a).doubleValue(), ((Number) b).doubleValue(), 0.0);
            return;
        }
        if (a instanceof String || a instanceof Boolean) {
            assertEquals(a, b);
            return;
        }
        if (a instanceof Map && b instanceof Map) {
            Map<?, ?> ma = (Map<?, ?>) a;
            Map<?, ?> mb = (Map<?, ?>) b;
            assertEquals(ma.keySet(), mb.keySet());
            for (Object key : ma.keySet()) {
                assertStructurallyEqual(ma.get(key), mb.get(key));
            }
            return;
        }
        if (a instanceof List && b instanceof List) {
            List<?> la = (List<?>) a;
            List<?> lb = (List<?>) b;
            assertEquals(la.size(), lb.size());
            for (int i = 0; i < la.size(); i++) {
                assertStructurallyEqual(la.get(i), lb.get(i));
            }
            return;
        }
        fail("Mismatched types: " + a.getClass() + " vs " + b.getClass());
    }
}