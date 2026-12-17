package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
import com.notcherry.lfm3pocket.telemetry.SubsystemId
import java.io.IOException
import java.time.ZonedDateTime
import java.util.function.BooleanSupplier
import java.util.function.Supplier

/**
 * Executes coding-harness style local workspace tools (`fs_list`, `fs_search`,
 * `fs_read`, `note_create`, `fs_append`, `fs_edit`, `fs_delete`)
 * strictly inside the user's SAF-mounted folder.
 */
class WorkspaceActionExecutor(
    workspaceConfigured: BooleanSupplier?,
    gatewaySupplier: Supplier<WorkspaceGateway?>?,
    clock: Supplier<ZonedDateTime?>?,
    workspaceLabelSupplier: Supplier<String?>?,
) : AndroidActionExecutor {
    private val workspaceConfigured: BooleanSupplier
    private val gatewaySupplier: Supplier<WorkspaceGateway?>
    private val clock: Supplier<ZonedDateTime?>
    private val workspaceLabelSupplier: Supplier<String?>

    init {
        if (workspaceConfigured == null || gatewaySupplier == null) {
            throw IllegalArgumentException("Missing workspace executor dependencies")
        }
        this.workspaceConfigured = workspaceConfigured
        this.gatewaySupplier = gatewaySupplier
        this.clock = clock ?: Supplier { ZonedDateTime.now() }
        this.workspaceLabelSupplier = workspaceLabelSupplier ?: Supplier { "" }
    }

    constructor(
        workspaceConfigured: BooleanSupplier?,
        gatewaySupplier: Supplier<WorkspaceGateway?>?,
    ) : this(workspaceConfigured, gatewaySupplier, Supplier { ZonedDateTime.now() }, Supplier { "" })

    constructor(
        workspaceConfigured: BooleanSupplier?,
        gatewaySupplier: Supplier<WorkspaceGateway?>?,
        clock: Supplier<ZonedDateTime?>?,
    ) : this(workspaceConfigured, gatewaySupplier, clock, Supplier { "" })

    override fun execute(
        approvedToolName: String?,
        validatedArguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val arguments = validatedArguments
        if (!workspaceConfigured.asBoolean) {
            return AndroidActionExecutor.ActionResult(
                false,
                "WORKSPACE_NOT_CONFIGURED",
                "No local workspace folder is selected. Pick a folder in Settings → Local Workspace.",
            )
        }
        val gateway: WorkspaceGateway?
        try {
            gateway = gatewaySupplier.get()
        } catch (e: RuntimeException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "WORKSPACE_UNAVAILABLE",
                "Local workspace is unavailable: " + safeMessage(e),
            )
        }
        if (gateway == null) {
            return AndroidActionExecutor.ActionResult(
                false,
                "WORKSPACE_NOT_CONFIGURED",
                "No local workspace folder is selected. Pick a folder in Settings → Local Workspace.",
            )
        }
        var result: AndroidActionExecutor.ActionResult
        if ("fs_list" == approvedToolName) {
            result = fsList(gateway, arguments)
        } else if ("fs_search" == approvedToolName) {
            result = fsSearch(gateway, arguments)
        } else if ("fs_read" == approvedToolName) {
            result = fsRead(gateway, arguments)
        } else if ("note_create" == approvedToolName) {
            result = noteCreate(gateway, arguments)
        } else if ("fs_write" == approvedToolName) {
            result = fsWrite(gateway, arguments)
        } else if ("fs_append" == approvedToolName) {
            result = fsAppend(gateway, arguments)
        } else if ("fs_edit" == approvedToolName) {
            result = fsEdit(gateway, arguments)
        } else if ("fs_delete" == approvedToolName) {
            result = fsDelete(gateway, arguments)
        } else {
            return AndroidActionExecutor.ActionResult(
                false,
                "UNKNOWN_TOOL",
                "This workspace tool is not enabled.",
            )
        }

        val resultStatus = result.status
        if (result.succeeded) {
            LocalTelemetryHub.recordHealthOk(
                SubsystemId.WORKSPACE_FS,
                0L,
                approvedToolName ?: "",
            )
        } else if ("INVALID_ARGUMENTS" == resultStatus) {
            val rawPath = if (arguments == null) "" else nonNull(arguments["path"])
            if (rawPath.contains("..")) {
                LocalTelemetryHub.recordSecurityAnomaly(
                    "WORKSPACE_FS",
                    "PARENT_TRAVERSAL",
                    approvedToolName ?: "",
                    3,
                )
            } else {
                LocalTelemetryHub.recordBreadcrumb(
                    "WORKSPACE",
                    "INVALID_PATH",
                    approvedToolName ?: "",
                    0L,
                )
            }
        } else if (resultStatus != null && resultStatus.endsWith("_FAILED")) {
            LocalTelemetryHub.recordHealthFail(
                SubsystemId.WORKSPACE_FS,
                resultStatus,
                "",
                0L,
                approvedToolName ?: "",
            )
        }
        return result
    }

    private fun fsList(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        val maxDepth = parseIntOrDefault(if (args == null) null else args["max_depth"], 2, 1, 4)
        try {
            val normalized = WorkspacePath.normalize(path, true)
            var entries: List<WorkspaceGateway.Entry>
            var effectivePath = normalized
            try {
                entries = gateway.list(normalized, maxDepth, MAX_LIST_ENTRIES)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, true)
                if (fallback == null) throw primaryError
                entries = gateway.list(fallback, maxDepth, MAX_LIST_ENTRIES)
                effectivePath = fallback
            }
            val location = formatLocation(effectivePath)
            if (entries.isEmpty()) {
                return AndroidActionExecutor.ActionResult(
                    true,
                    "FS_LIST_OK",
                    "UNTRUSTED_WORKSPACE Folder is empty: " + location,
                )
            }
            val out = StringBuilder("UNTRUSTED_WORKSPACE Listing ")
            out.append(location).append(" (").append(entries.size).append(" entries)")
            for (entry in entries) {
                out.append('\n').append(if (entry.directory) "[dir] " else "[file] ")
                    .append(entry.relativePath)
                if (!entry.directory) out.append(" (").append(entry.sizeBytes).append(" B)")
            }
            return AndroidActionExecutor.ActionResult(true, "FS_LIST_OK", out.toString())
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_LIST_FAILED",
                "Workspace folder permission expired (" + safeMessage(e) +
                    "). Re-pick the folder in Settings → Local Workspace.",
            )
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_LIST_FAILED",
                "Could not list workspace folder: " + safeMessage(e),
            )
        }
    }

    private fun fsSearch(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val query = (if (args == null) "" else nonNull(args["query"])).trim { it <= ' ' }
        val path = if (args == null) "" else nonNull(args["path"])
        if (query.isEmpty()) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "query is required")
        }
        // Small models sometimes call fs_search(query="*") or query="." when trying to list files.
        if ("*" == query || "*.*" == query || "." == query || "/" == query) {
            return fsList(gateway, args)
        }
        try {
            val normalized = WorkspacePath.normalize(path, true)
            var matches: List<WorkspaceGateway.SearchMatch>
            try {
                matches = gateway.search(query, normalized, MAX_SEARCH_MATCHES)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, true)
                if (fallback == null) throw primaryError
                matches = gateway.search(query, fallback, MAX_SEARCH_MATCHES)
            }
            if (matches.isEmpty()) {
                return AndroidActionExecutor.ActionResult(
                    true,
                    "FS_SEARCH_OK",
                    "UNTRUSTED_WORKSPACE No files or lines matched \"" + query + "\" in " +
                        formatLocation(normalized) + GroundedRetrieval.NOT_FOUND_INSTRUCTION,
                )
            }
            val out = StringBuilder("UNTRUSTED_WORKSPACE Found ")
            out.append(matches.size).append(" match(es) for \"").append(query).append('"')
            for (match in matches) {
                out.append('\n').append(match.relativePath)
                if (match.lineNumber > 0) out.append(':').append(match.lineNumber)
                if (match.preview.isNotEmpty()) out.append(" — ").append(match.preview)
            }
            out.append(GroundedRetrieval.searchInstruction(matches.map { it.preview }))
            return AndroidActionExecutor.ActionResult(true, "FS_SEARCH_OK", out.toString())
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_SEARCH_FAILED",
                "Workspace folder permission expired (" + safeMessage(e) +
                    "). Re-pick the folder in Settings → Local Workspace.",
            )
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_SEARCH_FAILED",
                "Workspace search failed: " + safeMessage(e),
            )
        }
    }

    private fun fsRead(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        val startLine = parseIntOrDefault(if (args == null) null else args["start_line"], 1, 1, 100000)
        val maxLines = parseIntOrDefault(if (args == null) null else args["max_lines"], 120, 1, 300)
        try {
            val normalized = WorkspacePath.normalize(path, false)
            var read: WorkspaceGateway.ReadResult
            try {
                read = gateway.read(normalized, startLine, maxLines)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, false)
                if (fallback == null) throw primaryError
                read = gateway.read(fallback, startLine, maxLines)
            }
            val out = StringBuilder("UNTRUSTED_WORKSPACE File ")
            out.append(read.relativePath)
                .append(" (lines ").append(read.startLine).append('-').append(read.endLine)
                .append(" of ").append(read.totalLines).append(")")
            if (read.truncated) out.append(" [truncated]")
            out.append('\n').append(read.numberedContent)
            out.append(GroundedRetrieval.CITATION_INSTRUCTION)
            return AndroidActionExecutor.ActionResult(true, "FS_READ_OK", out.toString())
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_READ_FAILED",
                "Workspace folder permission expired (" + safeMessage(e) +
                    "). Re-pick the folder in Settings → Local Workspace.",
            )
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_READ_FAILED",
                "Could not read file: " + safeMessage(e),
            )
        }
    }

    private fun noteCreate(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val title = (if (args == null) "" else nonNull(args["title"])).trim { it <= ' ' }
        val content = if (args == null) "" else nonNull(args["content"])
        val folder = (if (args == null) "" else nonNull(args["folder"])).trim { it <= ' ' }
        val tagsRaw = if (args == null) "" else nonNull(args["tags"])
        if (title.isEmpty()) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "title is required")
        }
        if (content.trim { it <= ' ' }.isEmpty()) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "content is required")
        }
        try {
            var normalizedFolder = WorkspacePath.normalize(folder, true)
            val strippedFolder = fallbackStrippingRootLabel(normalizedFolder, true)
            if (strippedFolder != null) normalizedFolder = strippedFolder
            val filename = WorkspacePath.noteFilename(title)
            val targetPath = if (normalizedFolder.isEmpty()) filename else normalizedFolder + "/" + filename
            val markdown = WorkspacePath.formatMarkdownNote(
                title,
                content,
                WorkspacePath.parseTags(tagsRaw),
                clock.get(),
            )
            val created = gateway.createFile(targetPath, markdown)
            return AndroidActionExecutor.ActionResult(
                true,
                "NOTE_CREATED",
                "UNTRUSTED_WORKSPACE Created note " + created,
            )
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "NOTE_CREATE_FAILED",
                "Could not create note: " + safeMessage(e),
            )
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "NOTE_CREATE_FAILED",
                "Could not create note: " + safeMessage(e),
            )
        }
    }

    private fun fsWrite(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        val content = if (args == null) "" else nonNull(args["content"])
        try {
            val normalized = WorkspacePath.normalize(path, false)
            for (seg in WorkspacePath.parseSegments(normalized, false)) {
                if (seg.startsWith(".")) {
                    throw IllegalArgumentException(
                        "fs_write cannot create hidden dot-prefixed paths (" + seg + ")",
                    )
                }
            }
            // Write the exact normalized relative path approved on the confirmation card (no silent
            // root-label stripping after confirmation; ADR 0055).
            val created = gateway.createFile(normalized, content)
            return AndroidActionExecutor.ActionResult(
                true,
                "FS_WRITTEN",
                "UNTRUSTED_WORKSPACE Created file " + created,
            )
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_WRITE_FAILED",
                "Could not create file: " + safeMessage(e),
            )
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_WRITE_FAILED",
                "Could not create file: " + safeMessage(e),
            )
        }
    }

    private fun fsAppend(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        val content = if (args == null) "" else nonNull(args["content"])
        if (content.isEmpty()) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "content is required")
        }
        try {
            val normalized = WorkspacePath.normalize(path, false)
            var updated: String
            try {
                updated = gateway.appendFile(normalized, content)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, false)
                if (fallback == null) throw primaryError
                updated = gateway.appendFile(fallback, content)
            }
            return AndroidActionExecutor.ActionResult(
                true,
                "FS_APPENDED",
                "UNTRUSTED_WORKSPACE Appended to " + updated,
            )
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_APPEND_FAILED",
                "Could not append to file: " + safeMessage(e),
            )
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_APPEND_FAILED",
                "Could not append to file: " + safeMessage(e),
            )
        }
    }

    private fun fsEdit(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        val oldText = if (args == null) "" else nonNull(args["old_text"])
        val newText = if (args == null) "" else nonNull(args["new_text"])
        if (oldText.isEmpty()) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "old_text is required")
        }
        try {
            val normalized = WorkspacePath.normalize(path, false)
            var res: WorkspaceGateway.EditResult
            try {
                res = gateway.editFile(normalized, oldText, newText)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, false)
                if (fallback == null) throw primaryError
                res = gateway.editFile(fallback, oldText, newText)
            }
            return AndroidActionExecutor.ActionResult(
                true,
                "FS_EDITED",
                "UNTRUSTED_WORKSPACE Updated " + res.relativePath + " (" + res.replacedCount +
                    " replacement)",
            )
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_EDIT_FAILED",
                "Could not edit file: " + safeMessage(e),
            )
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_EDIT_FAILED",
                "Could not edit file: " + safeMessage(e),
            )
        }
    }

    private fun fsDelete(
        gateway: WorkspaceGateway,
        args: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val path = if (args == null) "" else nonNull(args["path"])
        try {
            val normalized = WorkspacePath.normalize(path, false)
            var detail: String
            try {
                detail = gateway.deleteFile(normalized)
            } catch (primaryError: IOException) {
                val fallback = fallbackStrippingRootLabel(normalized, false)
                if (fallback == null) throw primaryError
                detail = gateway.deleteFile(fallback)
            }
            return AndroidActionExecutor.ActionResult(true, "FS_DELETED", "UNTRUSTED_WORKSPACE " + detail)
        } catch (e: IllegalArgumentException) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: IOException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_DELETE_FAILED",
                "Could not delete file: " + safeMessage(e),
            )
        } catch (e: SecurityException) {
            return AndroidActionExecutor.ActionResult(
                false,
                "FS_DELETE_FAILED",
                "Could not delete file: " + safeMessage(e),
            )
        }
    }

    private fun workspaceLabel(): String {
        try {
            val label = workspaceLabelSupplier.get()
            return label?.trim { it <= ' ' } ?: ""
        } catch (ignored: RuntimeException) {
            return ""
        }
    }

    private fun fallbackStrippingRootLabel(normalized: String, allowEmptyResult: Boolean): String? {
        val stripped = WorkspacePath.stripLeadingRootLabel(normalized, workspaceLabel())
        if (stripped == null) return null
        if (!allowEmptyResult && stripped.isEmpty()) return null
        return stripped
    }

    private fun formatLocation(normalized: String?): String {
        val label = workspaceLabel()
        if (normalized == null || normalized.isEmpty()) {
            return if (label.isEmpty()) "/" else label + " (/)"
        }
        return if (label.isEmpty()) normalized else label + "/" + normalized
    }

    private companion object {
        private const val MAX_LIST_ENTRIES = 120
        private const val MAX_SEARCH_MATCHES = 30

        private fun parseIntOrDefault(raw: String?, fallback: Int, min: Int, max: Int): Int {
            if (raw == null || raw.trim { it <= ' ' }.isEmpty()) return fallback
            try {
                val value = Integer.parseInt(raw.trim { it <= ' ' })
                return Math.max(min, Math.min(max, value))
            } catch (e: NumberFormatException) {
                return fallback
            }
        }

        private fun nonNull(value: String?): String = value ?: ""

        private fun safeMessage(e: Throwable): String {
            val msg = e.message
            return if (msg == null || msg.trim { it <= ' ' }.isEmpty()) {
                e.javaClass.simpleName
            } else {
                msg.trim { it <= ' ' }
            }
        }
    }
}
