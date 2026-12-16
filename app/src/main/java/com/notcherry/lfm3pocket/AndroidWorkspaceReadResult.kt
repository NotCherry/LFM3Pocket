package com.notcherry.lfm3pocket

import java.util.regex.Pattern

private const val MAX_READ_CHARS = 12_000

@Suppress("ThrowingExceptionsWithoutMessageOrCause") // Preserves Java NPE on null fullText.
internal fun formatWorkspaceReadResult(
    normalizedPath: String?,
    fullText: String?,
    startLine: Int,
    maxLines: Int,
): WorkspaceGateway.ReadResult {
    val text = fullText ?: throw NullPointerException()
    val lines =
        if (text.isEmpty()) {
            emptyArray<String>()
        } else {
            Pattern.compile("\\r?\\n").split(text, -1)
        }
    val total = lines.size
    val start = maxOf(1, startLine)
    val count = maxOf(1, minOf(maxLines, 300))
    if (total == 0 || start > total) {
        return WorkspaceGateway.ReadResult(
            normalizedPath,
            start,
            maxOf(start, total),
            total,
            false,
            "",
        )
    }
    val end = minOf(total, start + count - 1)
    val out = StringBuilder()
    var truncated = end < total
    var actualEnd = start
    for (line in start..end) {
        val row = line.toString() + ": " + lines[line - 1]
        if (out.length + row.length + 1 > MAX_READ_CHARS && out.length > 0) {
            truncated = true
            break
        }
        if (out.length > 0) out.append('\n')
        out.append(row)
        actualEnd = line
    }
    return WorkspaceGateway.ReadResult(
        normalizedPath,
        start,
        actualEnd,
        total,
        truncated,
        out.toString(),
    )
}
