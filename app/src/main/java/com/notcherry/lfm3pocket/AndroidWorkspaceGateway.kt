package com.notcherry.lfm3pocket

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

/**
 * Android SAF ([DocumentsContract]) implementation of [WorkspaceGateway].
 * Operates strictly within the user-picked persisted document tree URI (e.g. an Obsidian vault,
 * Syncthing folder, or local Notes folder) — 100% offline with zero MANAGE_EXTERNAL_STORAGE.
 */
@Suppress("TooManyFunctions", "UseRequire") // Mechanical conversion; preserves Java surface.
class AndroidWorkspaceGateway(
    context: Context?,
    treeUri: Uri?,
) : WorkspaceGateway {
    private class DocNode(
        val docId: String,
        name: String?,
        mime: String?,
        size: Long,
    ) {
        val name: String = name ?: ""
        val mime: String = mime ?: ""
        val size: Long = maxOf(0L, size)

        fun isDir(): Boolean = DocumentsContract.Document.MIME_TYPE_DIR == mime
    }

    private val resolver: ContentResolver
    private val treeUri: Uri
    private val rootDocId: String

    init {
        if (context == null || treeUri == null) {
            throw IllegalArgumentException("Missing context or workspace tree URI")
        }
        resolver = context.applicationContext.contentResolver
        this.treeUri = treeUri
        rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    }

    @Throws(IOException::class)
    override fun list(
        relativePath: String?,
        maxDepth: Int,
        maxEntries: Int,
    ): List<WorkspaceGateway.Entry> {
        val segments = WorkspacePath.parseSegments(relativePath, true)
        val startDocId =
            resolveDirectoryDocId(segments)
                ?: throw IOException("Folder not found: " + relativePath)
        val prefix = WorkspacePath.normalize(relativePath, true)
        val results = mutableListOf<WorkspaceGateway.Entry>()
        listRecursive(startDocId, prefix, 1, maxOf(1, maxDepth), maxOf(1, maxEntries), results)
        return results
    }

    private fun listRecursive(
        dirDocId: String,
        prefix: String,
        depth: Int,
        maxDepth: Int,
        maxEntries: Int,
        out: MutableList<WorkspaceGateway.Entry>,
    ) {
        if (out.size >= maxEntries) return
        val children = listChildren(dirDocId)
        for (child in children) {
            if (out.size >= maxEntries) return
            if (WorkspacePath.TRASH_DIR == child.name) continue
            val rel = if (prefix.isEmpty()) child.name else prefix + "/" + child.name
            out.add(WorkspaceGateway.Entry(rel, child.isDir(), child.size))
            if (child.isDir() && depth < maxDepth && out.size < maxEntries) {
                listRecursive(child.docId, rel, depth + 1, maxDepth, maxEntries, out)
            }
        }
    }

    @Suppress("ThrowingExceptionsWithoutMessageOrCause") // Preserves Java NPE on null query.
    @Throws(IOException::class)
    override fun search(
        query: String?,
        relativePath: String?,
        maxMatches: Int,
    ): List<WorkspaceGateway.SearchMatch> {
        val segments = WorkspacePath.parseSegments(relativePath, true)
        val startDocId =
            resolveDirectoryDocId(segments)
                ?: throw IOException("Folder not found: " + relativePath)
        val needle = (query ?: throw NullPointerException()).lowercase(Locale.ROOT)
        val prefix = WorkspacePath.normalize(relativePath, true)
        val matches = mutableListOf<WorkspaceGateway.SearchMatch>()
        val scanned = intArrayOf(0)
        searchRecursive(startDocId, prefix, needle, maxOf(1, maxMatches), scanned, matches)
        return matches
    }

    @Suppress(
        "CyclomaticComplexMethod",
        "LoopWithTooManyJumpStatements",
        "NestedBlockDepth",
        "ReturnCount",
    ) // Mechanical conversion; preserves the Java search traversal.
    private fun searchRecursive(
        dirDocId: String,
        prefix: String,
        needle: String,
        maxMatches: Int,
        scanned: IntArray,
        matches: MutableList<WorkspaceGateway.SearchMatch>,
    ) {
        if (matches.size >= maxMatches || scanned[0] >= MAX_SEARCH_FILES_SCANNED) return
        for (child in listChildren(dirDocId)) {
            if (matches.size >= maxMatches || scanned[0] >= MAX_SEARCH_FILES_SCANNED) return
            if (WorkspacePath.TRASH_DIR == child.name || ".git" == child.name) continue
            val rel = if (prefix.isEmpty()) child.name else prefix + "/" + child.name
            if (child.isDir()) {
                searchRecursive(child.docId, rel, needle, maxMatches, scanned, matches)
                continue
            }
            scanned[0]++
            if (rel.lowercase(Locale.ROOT).contains(needle)) {
                matches.add(WorkspaceGateway.SearchMatch(rel, 0, "[filename match]"))
                if (matches.size >= maxMatches) return
            }
            if (child.size > MAX_READ_BYTES || !isSearchableText(child)) continue
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.docId)
            try {
                val input = resolver.openInputStream(docUri)
                if (input != null) {
                    input.use { stream ->
                        val reader =
                            BufferedReader(
                                InputStreamReader(stream, StandardCharsets.UTF_8),
                            )
                        var lineNo = 0
                        var fileHits = 0
                        while (true) {
                            val line = reader.readLine()
                            if (line == null || lineNo >= 5000) break
                            lineNo++
                            if (line.lowercase(Locale.ROOT).contains(needle)) {
                                var preview = line.trim { it <= ' ' }
                                if (preview.length > 140) {
                                    preview = preview.substring(0, 137) + "…"
                                }
                                matches.add(
                                    WorkspaceGateway.SearchMatch(rel, lineNo, preview),
                                )
                                fileHits++
                                if (matches.size >= maxMatches || fileHits >= 4) break
                            }
                        }
                    }
                }
            } catch (ignored: IOException) {
                // Mechanical conversion; preserves Java ignored per-file read failure.
            } catch (ignored: SecurityException) {
                // Mechanical conversion; preserves Java ignored per-file read failure.
            }
        }
    }

    @Throws(IOException::class)
    override fun read(
        relativePath: String?,
        startLine: Int,
        maxLines: Int,
    ): WorkspaceGateway.ReadResult {
        val segments = WorkspacePath.parseSegments(relativePath, false)
        val node = resolveNode(segments)
        if (node == null || node.isDir()) {
            throw IOException("File not found: " + relativePath)
        }
        if (node.size > MAX_READ_BYTES) {
            throw IOException("File exceeds 512 KB read limit (" + node.size + " bytes)")
        }
        val text = readDocumentText(node.docId)
        return formatReadResult(
            WorkspacePath.normalize(relativePath, false),
            text,
            startLine,
            maxLines,
        )
    }

    @Throws(IOException::class)
    override fun createFile(
        relativePath: String?,
        content: String?,
    ): String {
        val segments = WorkspacePath.parseSegments(relativePath, false)
        if (resolveNode(segments) != null) {
            throw IOException(
                "File already exists: " + relativePath +
                    " (use fs_append or fs_edit instead)",
            )
        }
        val parentDocId = ensureParentDirectories(segments)
        val filename = segments[segments.size - 1]
        val mime = resolveMimeType(filename)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val createdUri =
            DocumentsContract.createDocument(resolver, parentUri, mime, filename)
                ?: throw IOException("Android SAF refused to create file: " + relativePath)
        writeDocumentText(createdUri, content)
        val actualName = queryDisplayName(createdUri)
        if (actualName != null &&
            actualName.trim { it <= ' ' }.isNotEmpty() &&
            actualName != filename
        ) {
            val actualSegments = segments.toMutableList()
            actualSegments[actualSegments.size - 1] = actualName.trim { it <= ' ' }
            return actualSegments.joinToString("/")
        }
        return WorkspacePath.normalize(relativePath, false)
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun queryDisplayName(docUri: Uri): String? {
        try {
            val cursor =
                resolver.query(
                    docUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )
            if (cursor != null) {
                cursor.use { c ->
                    if (c.moveToFirst()) {
                        return c.getString(0)
                    }
                }
            }
        } catch (ignored: RuntimeException) {
            // Fall back to requested path if provider rejects projection.
        }
        return null
    }

    @Suppress("ThrowingExceptionsWithoutMessageOrCause", "ThrowsCount") // Java NPE on null content.
    @Throws(IOException::class)
    override fun appendFile(relativePath: String?, content: String?): String {
        val segments = WorkspacePath.parseSegments(relativePath, false)
        val node = resolveNode(segments)
        if (node == null || node.isDir()) {
            throw IOException("File not found: " + relativePath)
        }
        if (node.size > MAX_READ_BYTES) {
            throw IOException("File exceeds 512 KB edit limit")
        }
        val existing = readDocumentText(node.docId)
        val updated = StringBuilder(existing)
        if (updated.isNotEmpty() && updated[updated.length - 1] != '\n') {
            updated.append('\n')
        }
        updated.append(content)
        if (!(content ?: throw NullPointerException()).endsWith("\n")) updated.append('\n')
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, node.docId)
        writeDocumentText(docUri, updated.toString())
        return WorkspacePath.normalize(relativePath, false)
    }

    @Suppress("ThrowingExceptionsWithoutMessageOrCause", "ThrowsCount") // Java NPE on null oldText.
    @Throws(IOException::class)
    override fun editFile(
        relativePath: String?,
        oldText: String?,
        newText: String?,
    ): WorkspaceGateway.EditResult {
        val segments = WorkspacePath.parseSegments(relativePath, false)
        val node = resolveNode(segments)
        if (node == null || node.isDir()) {
            throw IOException("File not found: " + relativePath)
        }
        if (node.size > MAX_READ_BYTES) {
            throw IOException("File exceeds 512 KB edit limit")
        }
        val existing = readDocumentText(node.docId)
        val old = oldText ?: throw NullPointerException()
        val first = existing.indexOf(old)
        if (first < 0) {
            throw IOException("old_text was not found in " + relativePath)
        }
        val second = existing.indexOf(old, first + old.length)
        if (second >= 0) {
            throw IOException(
                "old_text matched multiple places in " + relativePath +
                    "; provide more surrounding context so the edit is unique",
            )
        }
        val updated =
            existing.substring(0, first) + newText +
                existing.substring(first + old.length)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, node.docId)
        writeDocumentText(docUri, updated)
        return WorkspaceGateway.EditResult(WorkspacePath.normalize(relativePath, false), 1)
    }

    @Throws(IOException::class)
    override fun deleteFile(relativePath: String?): String {
        val segments = WorkspacePath.parseSegments(relativePath, false)
        val node = resolveNode(segments)
        if (node == null || node.isDir()) {
            throw IOException("File not found: " + relativePath)
        }
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, node.docId)
        val deleted = DocumentsContract.deleteDocument(resolver, docUri)
        if (!deleted) {
            throw IOException("Android SAF could not delete " + relativePath)
        }
        return "Deleted " + WorkspacePath.normalize(relativePath, false)
    }

    private fun resolveDirectoryDocId(segments: List<String>): String? {
        if (segments.isEmpty()) return rootDocId
        val node = resolveNode(segments)
        return if (node != null && node.isDir()) node.docId else null
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun resolveNode(segments: List<String>): DocNode? {
        var currentId = rootDocId
        var current: DocNode? = null
        for (i in segments.indices) {
            val target = segments[i]
            val found = findChild(currentId, target) ?: return null
            current = found
            currentId = found.docId
            if (i + 1 < segments.size && !found.isDir()) return null
        }
        return current
    }

    @Throws(IOException::class)
    private fun ensureParentDirectories(segments: List<String>): String {
        var currentId = rootDocId
        for (i in 0 until segments.size - 1) {
            val folderName = segments[i]
            val existing = findChild(currentId, folderName)
            if (existing != null) {
                if (!existing.isDir()) {
                    throw IOException(
                        "Path component is a file, not a folder: " + folderName,
                    )
                }
                currentId = existing.docId
            } else {
                val parentUri =
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, currentId)
                val createdDir =
                    DocumentsContract.createDocument(
                        resolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        folderName,
                    ) ?: throw IOException("Could not create folder: " + folderName)
                currentId = DocumentsContract.getDocumentId(createdDir)
            }
        }
        return currentId
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun findChild(dirDocId: String, exactName: String): DocNode? {
        val children = listChildren(dirDocId)
        for (child in children) {
            if (exactName == child.name) return child
        }
        for (child in children) {
            if (exactName.equals(child.name, ignoreCase = true)) return child
        }
        return null
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun listChildren(dirDocId: String): List<DocNode> {
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val result = mutableListOf<DocNode>()
        try {
            val cursor: Cursor? = resolver.query(childrenUri, PROJECTION, null, null, null)
            if (cursor != null) {
                cursor.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val name = c.getString(1)
                        val mime = c.getString(2)
                        val size = if (c.isNull(3)) 0L else c.getLong(3)
                        if (id != null && name != null) {
                            result.add(DocNode(id, name, mime, size))
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (ignored: RuntimeException) {
            // Mechanical conversion; preserves Java ignored provider failure.
        }
        result.sortWith(
            compareBy<DocNode> { !it.isDir() }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )
        return result
    }

    @Throws(IOException::class)
    private fun readDocumentText(docId: String): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val input =
            resolver.openInputStream(docUri)
                ?: throw IOException("Could not open input stream")
        return input.use { stream ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            var total = 0
            var n = stream.read(chunk)
            while (n != -1) {
                if (total + n > MAX_READ_BYTES) {
                    throw IOException("File exceeds 512 KB read limit")
                }
                buf.write(chunk, 0, n)
                total += n
                n = stream.read(chunk)
            }
            String(buf.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    @Suppress("ThrowingExceptionsWithoutMessageOrCause") // Preserves Java NPE on null content.
    @Throws(IOException::class)
    private fun writeDocumentText(docUri: Uri, content: String?) {
        // "wt" truncates cleanly across Storage Access Framework providers.
        val output =
            resolver.openOutputStream(docUri, "wt")
                ?: throw IOException("Could not open output stream for writing")
        output.use { stream ->
            stream.write(
                (content ?: throw NullPointerException())
                    .toByteArray(StandardCharsets.UTF_8),
            )
            stream.flush()
        }
    }

    companion object {
        private const val MAX_READ_BYTES = 512L * 1024L
        private const val MAX_READ_CHARS = 12_000
        private const val MAX_SEARCH_FILES_SCANNED = 200

        private val PROJECTION =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )

        /** Resolves a human-readable display label for a SAF tree URI. */
        @Suppress("ReturnCount", "TooGenericExceptionCaught") // Java guard returns/catch.
        @JvmStatic
        fun queryTreeLabel(context: Context?, treeUri: Uri?): String {
            if (context == null || treeUri == null) return ""
            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
                val cursor =
                    context.contentResolver.query(
                        docUri,
                        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )
                if (cursor != null) {
                    cursor.use { c ->
                        if (c.moveToFirst()) {
                            val name = c.getString(0)
                            if (name != null) {
                                val trimmed = name.trim { it <= ' ' }
                                if (trimmed.isNotEmpty()) return trimmed
                            }
                        }
                    }
                }
                if (rootId != null && rootId.isNotEmpty()) {
                    val slash = rootId.lastIndexOf('/')
                    val colon = rootId.lastIndexOf(':')
                    val cut = maxOf(slash, colon)
                    if (cut >= 0 && cut + 1 < rootId.length) {
                        return rootId.substring(cut + 1)
                    }
                    return rootId
                }
            } catch (ignored: RuntimeException) {
                // Mechanical conversion; preserves Java ignored provider failure.
            }
            return treeUri.lastPathSegment ?: "Workspace"
        }

        @JvmStatic
        @JvmName("hasExplicitExtension")
        internal fun hasExplicitExtension(filename: String?): Boolean {
            if (filename == null) return false
            val dot = filename.lastIndexOf('.')
            return dot > 0 && dot < filename.length - 1
        }

        /**
         * Resolves an accurate MIME type for SAF providers (Drive, Nextcloud, OEM files) using
         * [MimeTypeMap] with common text/code defaults, falling back to
         * `application/octet-stream` only for unknown explicit extensions so Android does
         * not append a spurious `.txt` suffix.
         */
        @Suppress("ReturnCount", "TooGenericExceptionCaught") // Java guard returns/catch.
        @JvmStatic
        @JvmName("resolveMimeType")
        internal fun resolveMimeType(filename: String?): String {
            if (filename == null || !hasExplicitExtension(filename)) return "text/plain"
            val ext =
                filename
                    .substring(filename.lastIndexOf('.') + 1)
                    .lowercase(Locale.ROOT)
            when (ext) {
                "md", "markdown" -> return "text/markdown"
                "txt" -> return "text/plain"
                "json" -> return "application/json"
                "csv" -> return "text/csv"
                "xml" -> return "application/xml"
                "html", "htm" -> return "text/html"
                else -> Unit
            }
            try {
                val map = MimeTypeMap.getSingleton()
                if (map != null) {
                    val detected = map.getMimeTypeFromExtension(ext)
                    if (detected != null && detected.trim { it <= ' ' }.isNotEmpty()) {
                        return detected
                    }
                }
            } catch (ignored: RuntimeException) {
                // Host JVM unit tests stub MimeTypeMap.
            }
            return "application/octet-stream"
        }

        private fun isSearchableText(child: DocNode): Boolean {
            if (child.mime.startsWith("text/")) return true
            return WorkspacePath.isReadableTextExtension(child.name)
        }

        @Suppress("ThrowingExceptionsWithoutMessageOrCause") // Preserves Java NPE on null fullText.
        @JvmStatic
        @JvmName("formatReadResult")
        internal fun formatReadResult(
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
    }
}
