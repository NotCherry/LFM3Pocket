package com.notcherry.lfm3pocket

import java.io.IOException

/**
 * Offline local workspace abstraction backed by Android SAF ([AndroidWorkspaceGateway])
 * in production and a temp directory ([FileWorkspaceGateway]) in JVM unit tests.
 */
interface WorkspaceGateway {
    class Entry(
        relativePath: String?,
        @JvmField val directory: Boolean,
        sizeBytes: Long,
    ) {
        @JvmField
        val relativePath: String = relativePath ?: ""

        @JvmField
        val sizeBytes: Long = maxOf(0L, sizeBytes)
    }

    class SearchMatch(
        relativePath: String?,
        @JvmField val lineNumber: Int,
        preview: String?,
    ) {
        @JvmField
        val relativePath: String = relativePath ?: ""

        @JvmField
        val preview: String = preview ?: ""
    }

    @Suppress("LongParameterList") // Preserves existing Java constructor signature during Stage 1 conversion.
    class ReadResult(
        @JvmField val relativePath: String?,
        @JvmField val startLine: Int,
        @JvmField val endLine: Int,
        @JvmField val totalLines: Int,
        @JvmField val truncated: Boolean,
        numberedContent: String?,
    ) {
        @JvmField
        val numberedContent: String = numberedContent ?: ""
    }

    class EditResult(
        @JvmField val relativePath: String?,
        @JvmField val replacedCount: Int,
    )

    @Throws(IOException::class)
    fun list(relativePath: String?, maxDepth: Int, maxEntries: Int): List<Entry>

    @Throws(IOException::class)
    fun search(query: String?, relativePath: String?, maxMatches: Int): List<SearchMatch>

    @Throws(IOException::class)
    fun read(relativePath: String?, startLine: Int, maxLines: Int): ReadResult

    @Throws(IOException::class)
    fun createFile(relativePath: String?, content: String?): String

    @Throws(IOException::class)
    fun appendFile(relativePath: String?, content: String?): String

    @Throws(IOException::class)
    fun editFile(relativePath: String?, oldText: String?, newText: String?): EditResult

    @Throws(IOException::class)
    fun deleteFile(relativePath: String?): String
}
