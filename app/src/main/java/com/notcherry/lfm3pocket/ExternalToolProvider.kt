package com.notcherry.lfm3pocket

/**
 * Unified extension point for dynamically discovered external tools:
 * - Offline custom local URI/Intent shortcuts ([CustomShortcutStore])
 * - Open MCP Streamable HTTP servers — local Termux, LAN, or remote HTTPS ([McpToolProvider])
 * - Future Android 16+ (API 36+) `AppFunctionManager` native app integrations
 *
 * All discovered tools are advertised as `defer_loading: true` in [LfmToolCatalog]
 * so the static system prompt stays compact, and every execution routes through
 * [ToolCoordinator] with explicit user confirmation by default.
 */
interface ExternalToolProvider {
    /** Stable provider prefix (e.g. `"shortcut"`, `"mcp"`, `"appfn"`). */
    fun providerId(): String

    /** Returns currently enabled deferred [LfmToolCatalog.ToolSpec] entries for discovery. */
    fun discoverTools(): List<LfmToolCatalog.ToolSpec>

    /** Returns true when this provider owns and currently allows [toolWireName]. */
    fun supportsTool(toolWireName: String?): Boolean

    /** Human-readable preview for the ToolCoordinator confirmation card. */
    fun formatForDisplay(toolWireName: String?, arguments: Map<String, @JvmSuppressWildcards Any?>?): String

    /** Executes an already user-approved external tool call. */
    fun execute(
        toolWireName: String?,
        arguments: Map<String, @JvmSuppressWildcards Any?>?,
    ): AndroidActionExecutor.ActionResult
}
