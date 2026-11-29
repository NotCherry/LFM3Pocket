package com.notcherry.lfm3pocket;

import java.util.Random;
import java.util.function.BiConsumer;

/**
 * Lightweight dependency-free property test runner for JUnit 4.
 * Iteration count: {@code -Dhanami.propertyTest.iterations=N} or Gradle {@code -Phanami.propertyTest.iterations=N}.
 * Reproduce failures: {@code -Dhanami.propertyTest.seed=S} (per-test override via {@link #runNamed}).
 */
public final class PropertyTestHarness {
    public static final String ITERATIONS_PROPERTY = "hanami.propertyTest.iterations";
    public static final String SEED_PROPERTY = "hanami.propertyTest.seed";
    public static final int DEFAULT_ITERATIONS = 200;

    private PropertyTestHarness() {}

    public static int iterations() {
        String fromSys = System.getProperty(ITERATIONS_PROPERTY);
        if (fromSys != null && !fromSys.isEmpty()) {
            return Math.max(1, Integer.parseInt(fromSys.trim()));
        }
        return DEFAULT_ITERATIONS;
    }

    public static long globalSeed() {
        String fromSys = System.getProperty(SEED_PROPERTY);
        if (fromSys != null && !fromSys.isEmpty()) {
            return Long.parseLong(fromSys.trim());
        }
        return 0x4E6F746368657279L; // stable default when unset ("Notcherry"-ish)
    }

    public static void run(String caseName, BiConsumer<Random, Integer> body) {
        runNamed(caseName, globalSeed() ^ caseName.hashCode(), body);
    }

    public static void runNamed(String caseName, long seed, BiConsumer<Random, Integer> body) {
        String perCaseSeed = System.getProperty(SEED_PROPERTY + "." + caseName);
        if (perCaseSeed != null && !perCaseSeed.isEmpty()) {
            seed = Long.parseLong(perCaseSeed.trim());
        }
        Random rng = new Random(seed);
        int n = iterations();
        for (int i = 0; i < n; i++) {
            try {
                body.accept(rng, i);
            } catch (Throwable t) {
                String msg = "Property [" + caseName + "] failed at iteration " + i
                        + " (seed=" + seed + ", iterations=" + n + "): " + t.getMessage();
                if (t instanceof AssertionError) {
                    throw new AssertionError(msg, t);
                }
                throw new AssertionError(msg + " (" + t.getClass().getSimpleName() + ")", t);
            }
        }
    }

    /** Printable ASCII and selected edge bytes for fuzz strings. */
    public static String randomText(Random rng, int maxLen) {
        int len = rng.nextInt(maxLen + 1);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            int pick = rng.nextInt(100);
            if (pick < 40) {
                sb.append((char) ('a' + rng.nextInt(26)));
            } else if (pick < 55) {
                sb.append((char) ('0' + rng.nextInt(10)));
            } else if (pick < 70) {
                sb.append((char) (0x20 + rng.nextInt(95)));
            } else if (pick < 85) {
                sb.append((char) rng.nextInt(0x800));
            } else {
                sb.append((char) (rng.nextBoolean() ? '\n' : '\t'));
            }
        }
        return sb.toString();
    }

    public static String randomPathLike(Random rng, int maxLen) {
        int segments = 1 + rng.nextInt(6);
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < segments; s++) {
            if (s > 0) sb.append('/');
            int segLen = 1 + rng.nextInt(Math.min(40, maxLen));
            for (int i = 0; i < segLen; i++) {
                int pick = rng.nextInt(12);
                switch (pick) {
                    case 0: sb.append('.'); break;
                    case 1: sb.append('.'); sb.append('.'); break;
                    case 2: sb.append('%'); sb.append('2'); sb.append('e'); break;
                    case 3: sb.append('\\'); break;
                    case 4: sb.append(':'); break;
                    case 5: sb.append((char) 0); break;
                    case 6: sb.append('\u202e'); break; // RTL override
                    default:
                        sb.append((char) ('a' + rng.nextInt(26)));
                        break;
                }
            }
        }
        if (rng.nextBoolean()) sb.insert(0, '/');
        if (rng.nextBoolean()) sb.insert(0, "  ");
        if (sb.length() > maxLen) return sb.substring(0, maxLen);
        return sb.toString();
    }

    public static String randomJsonLike(Random rng, int maxLen) {
        StringBuilder sb = new StringBuilder();
        sb.append(randomJsonValue(rng, 0, 4));
        String out = sb.toString();
        if (out.length() > maxLen) return out.substring(0, maxLen);
        // Sometimes append trailing garbage
        if (rng.nextInt(5) == 0) out = out + randomText(rng, 20);
        return out.length() > maxLen ? out.substring(0, maxLen) : out;
    }

    private static String randomJsonValue(Random rng, int depth, int maxDepth) {
        if (depth > maxDepth) return "\"x\"";
        switch (rng.nextInt(8)) {
            case 0: return "null";
            case 1: return rng.nextBoolean() ? "true" : "false";
            case 2: return String.valueOf(rng.nextInt() - rng.nextInt());
            case 3:
                return "\"" + escapeJsonString(randomText(rng, 24)) + "\"";
            case 4: {
                int n = rng.nextInt(4);
                StringBuilder a = new StringBuilder("[");
                for (int i = 0; i < n; i++) {
                    if (i > 0) a.append(',');
                    a.append(randomJsonValue(rng, depth + 1, maxDepth));
                }
                return a.append(']').toString();
            }
            default: {
                int n = rng.nextInt(4);
                StringBuilder o = new StringBuilder("{");
                for (int i = 0; i < n; i++) {
                    if (i > 0) o.append(',');
                    o.append('"').append('k').append(i).append('"').append(':');
                    o.append(randomJsonValue(rng, depth + 1, maxDepth));
                }
                return o.append('}').toString();
            }
        }
    }

    private static String escapeJsonString(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') out.append('\\');
            if (c >= 0x20 && c != 0x7f) out.append(c);
            else if (c == '\n') out.append("\\n");
            else if (c == '\t') out.append("\\t");
        }
        return out.toString();
    }
}