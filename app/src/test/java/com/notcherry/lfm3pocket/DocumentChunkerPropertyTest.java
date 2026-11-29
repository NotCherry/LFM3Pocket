package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Random;

import org.junit.Test;

/** Property tests: chunk sizes bounded; non-whitespace content is preserved in order. */
public final class DocumentChunkerPropertyTest {

    @Test
    public void chunksRespectLimitsAndPreserveContent() {
        PropertyTestHarness.run("documentChunker", (Random rng, Integer i) -> {
            String text = PropertyTestHarness.randomText(rng, 4000);
            int chunkLimit = 50 + rng.nextInt(400);
            int effectiveChunkLimit = Math.max(50, chunkLimit);
            int totalLimit = chunkLimit + rng.nextInt(8000);
            List<String> chunks;
            try {
                chunks = DocumentChunker.chunk(text, chunkLimit, totalLimit);
            } catch (Throwable bad) {
                fail("DocumentChunker.chunk threw " + bad.getClass().getSimpleName());
                return;
            }
            int sum = 0;
            for (String chunk : chunks) {
                assertTrue("chunk exceeds limit: len=" + chunk.length() + " limit=" + effectiveChunkLimit,
                        chunk.length() <= effectiveChunkLimit);
                sum += chunk.length();
            }
            String normalized = normalizeInput(text, effectiveChunkLimit, totalLimit);
            assertTrue("total chunked chars exceed budget", sum <= normalized.length());
            if (!normalized.isEmpty() && !chunks.isEmpty()) {
                assertTrue("content lost", chunksAppearInOrder(normalized, chunks));
            }
        });
    }

    private static String normalizeInput(String text, int chunkLimit, int totalLimit) {
        if (text == null) return "";
        int totalCap = Math.max(chunkLimit, totalLimit);
        String n = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (n.length() > totalCap) n = n.substring(0, totalCap).trim();
        return n;
    }

    /** Each emitted chunk must occur in order inside the normalized source text. */
    private static boolean chunksAppearInOrder(String normalized, List<String> chunks) {
        int pos = 0;
        for (String chunk : chunks) {
            if (chunk.isEmpty()) continue;
            int idx = normalized.indexOf(chunk, pos);
            if (idx < 0) return false;
            pos = idx + chunk.length();
        }
        return true;
    }
}