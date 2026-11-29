package com.notcherry.lfm3pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Splits extracted document text into bounded prompt chunks. */
final class DocumentChunker {
    static final int DEFAULT_MAX_TOTAL_CHARS = 12000;

    private DocumentChunker() {}

    /** Package-visible for JVM property tests (same normalization as {@link #chunk}). */
    static String normalizeDocumentText(String text, int maxChunkChars, int maxTotalChars) {
        if (text == null) return "";
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.isEmpty()) return "";
        int chunkLimit = Math.max(50, maxChunkChars);
        int totalLimit = Math.max(chunkLimit, maxTotalChars);
        if (normalized.length() > totalLimit) {
            normalized = normalized.substring(0, safeTruncateIndex(normalized, totalLimit)).trim();
        }
        return normalized;
    }

    static List<String> chunk(String text, int maxChunkChars, int maxTotalChars) {
        String normalized = normalizeDocumentText(text, maxChunkChars, maxTotalChars);
        if (normalized.isEmpty()) return Collections.emptyList();
        int chunkLimit = Math.max(50, maxChunkChars);

        ArrayList<String> chunks = new ArrayList<>();
        int index = 0;
        while (index < normalized.length()) {
            int end = Math.min(normalized.length(), index + chunkLimit);
            if (end < normalized.length()) {
                int split = lastBreak(normalized, index, end);
                if (split > index + (chunkLimit / 2)) end = split;
            }
            end = clampChunkEnd(normalized, index, end, chunkLimit);
            String chunk = normalized.substring(index, end).trim();
            if (!chunk.isEmpty()) chunks.add(chunk);
            index = end;
            while (index < normalized.length() && Character.isWhitespace(normalized.charAt(index))) index++;
        }
        return chunks;
    }

    private static int safeTruncateIndex(String text, int maxChars) {
        if (maxChars <= 0) return 0;
        if (maxChars >= text.length()) return text.length();
        int cut = maxChars;
        if (Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
        return cut;
    }

    /** Keeps {@code end <= index + chunkLimit} and never splits a UTF-16 surrogate pair. */
    private static int clampChunkEnd(String text, int index, int end, int chunkLimit) {
        int maxEnd = Math.min(text.length(), index + chunkLimit);
        if (end > maxEnd) end = maxEnd;
        if (end < text.length() && end > index && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        if (end <= index) end = Math.min(text.length(), index + 1);
        return end;
    }

    private static int lastBreak(String text, int start, int end) {
        int paragraph = text.lastIndexOf("\n\n", end);
        if (paragraph >= start) return paragraph;
        int line = text.lastIndexOf('\n', end);
        if (line >= start) return line;
        int space = text.lastIndexOf(' ', end);
        if (space >= start) return space;
        return end;
    }
}
