package com.notcherry.lfm3pocket

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Manages configured MCP servers, caches discovered tools for offline prompt/grammar loading,
 * and implements [ExternalToolProvider] so MCP tools work seamlessly via `search_tools`
 * and [ToolCoordinator] user confirmation.
 */
@Suppress("TooManyFunctions")
class McpToolProvider @JvmOverloads constructor(
    readJson: Supplier<String>?,
    writeJson: Consumer<String>?,
    caller: Caller? = DEFAULT_CALLER,
) : ExternalToolProvider {
    interface Caller {
        @Throws(IOException::class)
        fun listTools(server: McpServerConfig): List<McpServerConfig.ToolDef>

        @Throws(IOException::class)
        fun callTool(
            server: McpServerConfig,
            remoteToolName: String,
            arguments: Map<String, @JvmSuppressWildcards Any?>,
        ): AndroidActionExecutor.ActionResult
    }

    private class Resolved(
        val server: McpServerConfig,
        val tool: McpServerConfig.ToolDef,
    )

    private val readJson: Supplier<String>
    private val writeJson: Consumer<String>
    private val caller: Caller

    init {
        require(readJson != null && writeJson != null && caller != null) {
            "Missing MCP provider dependencies"
        }
        this.readJson = readJson
        this.writeJson = writeJson
        this.caller = caller
    }

    fun listServers(): List<McpServerConfig> =
        McpServerConfig.deserializeList(readJson.get())

    fun addOrReplace(config: McpServerConfig?) {
        requireNotNull(config) { "config is required" }
        val current = ArrayList(listServers())
        current.removeIf { it.id == config.id }
        check(current.size < MAX_SERVERS) { "Maximum of 16 MCP servers reached" }
        current.add(config)
        writeJson.accept(McpServerConfig.serializeList(current))
    }

    fun remove(serverId: String?): Boolean {
        val current = ArrayList(listServers())
        val removed = current.removeIf { it.id == serverId }
        if (removed) writeJson.accept(McpServerConfig.serializeList(current))
        return removed
    }

    /** Queries `tools/list` on one configured server and persists the discovered tools. */
    @Throws(IOException::class)
    fun syncServer(serverId: String?): List<McpServerConfig.ToolDef> {
        val current = ArrayList(listServers())
        for (i in current.indices) {
            val s = current[i]
            if (s.id == serverId) {
                val discovered = caller.listTools(s)
                current[i] = s.withCachedTools(discovered)
                writeJson.accept(McpServerConfig.serializeList(current))
                return discovered
            }
        }
        throw IOException("MCP server not found: $serverId")
    }

    /** Coroutine entry point for syncing a server off the main thread. */
    @Throws(IOException::class)
    suspend fun syncServerAsync(
        serverId: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): List<McpServerConfig.ToolDef> = withContext(ioDispatcher) {
        syncServer(serverId)
    }

    /**
     * Untrusted `destructiveHint` escalates to the taint-aware confirmation card (ADR 0025).
     * `readOnlyHint` never relaxes Hanami's required MCP confirmation.
     */
    fun destructiveHintRequiresTaintWarning(wireName: String?): Boolean {
        val resolved = resolve(wireName)
        return resolved != null && resolved.tool.annotations.destructiveHint
    }

    fun toolDefForWire(wireName: String?): McpServerConfig.ToolDef? =
        resolve(wireName)?.tool

    private fun resolve(wireName: String?): Resolved? {
        if (wireName == null || !wireName.startsWith("mcp.")) return null
        return listServers()
            .asSequence()
            .filter { it.enabled }
            .firstNotNullOfOrNull { server ->
                server.cachedTools
                    .firstOrNull { def -> wireName == server.wireNameFor(def.name) }
                    ?.let { def -> Resolved(server, def) }
            }
    }

    @Suppress("FunctionOnlyReturningConstant")
    override fun providerId(): String = "mcp"

    override fun discoverTools(): List<LfmToolCatalog.ToolSpec> {
        val out = ArrayList<LfmToolCatalog.ToolSpec>()
        for (s in listServers()) {
            if (!s.enabled) continue
            for (def in s.cachedTools) {
                out.add(s.toToolSpec(def))
            }
        }
        return out
    }

    override fun supportsTool(toolWireName: String?): Boolean = resolve(toolWireName) != null

    override fun formatForDisplay(
        toolWireName: String?,
        arguments: Map<String, @JvmSuppressWildcards Any?>?,
    ): String {
        val resolved = resolve(toolWireName)
        val out = StringBuilder()
        if (resolved == null) {
            out.append("MCP tool\nName: ").append(toolWireName)
        } else {
            out.append("MCP tool: ").append(resolved.tool.name)
            out.append("\nServer: ").append(resolved.server.label)
            out.append("\nEndpoint: ").append(resolved.server.url)
        }
        if (!arguments.isNullOrEmpty()) {
            for ((key, value) in arguments) {
                var formatted = value.toString()
                if (formatted.length > 160) formatted = formatted.substring(0, 157) + "…"
                out.append('\n').append(key).append(": ").append(formatted)
            }
        }
        return out.toString()
    }

    override fun execute(
        toolWireName: String?,
        arguments: Map<String, @JvmSuppressWildcards Any?>?,
    ): AndroidActionExecutor.ActionResult {
        val resolved = resolve(toolWireName)
            ?: return AndroidActionExecutor.ActionResult(
                false,
                "MCP_TOOL_UNAVAILABLE",
                "That MCP server or tool is disabled or no longer synced.",
            )
        return try {
            val coerced = coerceArgumentsForSchema(resolved.tool.inputSchemaJson, arguments)
            caller.callTool(resolved.server, resolved.tool.name, coerced)
        } catch (e: IOException) {
            val msg = e.message ?: e.javaClass.simpleName
            AndroidActionExecutor.ActionResult(
                false,
                "MCP_CALL_FAILED",
                "MCP call failed (${resolved.server.label}): $msg",
            )
        }
    }

    /** Coroutine entry point for executing an approved MCP tool call off the main thread. */
    suspend fun executeAsync(
        toolWireName: String,
        arguments: Map<String, Any?>?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): AndroidActionExecutor.ActionResult = withContext(ioDispatcher) {
        execute(toolWireName, arguments)
    }

    companion object {
        private const val MAX_SERVERS = 16

        @JvmField
        val DEFAULT_CALLER: Caller = object : Caller {
            @Throws(IOException::class)
            override fun listTools(server: McpServerConfig): List<McpServerConfig.ToolDef> =
                McpClient.listTools(server)

            @Throws(IOException::class)
            override fun callTool(
                server: McpServerConfig,
                remoteToolName: String,
                arguments: Map<String, @JvmSuppressWildcards Any?>,
            ): AndroidActionExecutor.ActionResult =
                McpClient.callTool(server, remoteToolName, arguments)
        }

        /**
         * Coerces string values produced by LFM3 XML tool calls (`<parameter=n>5</parameter>`)
         * into the JSON types declared by the MCP tool's `inputSchema` (`integer`,
         * `number`, `boolean`, `array`, `object`) so strict MCP servers
         * (FastMCP/Pydantic/Zod) accept typed arguments. Unparseable values are kept as-is.
         */
        @JvmStatic
        @Suppress("UNCHECKED_CAST")
        fun coerceArgumentsForSchema(
            inputSchemaJson: String?,
            arguments: Map<String, @JvmSuppressWildcards Any?>?,
        ): Map<String, @JvmSuppressWildcards Any?> {
            if (arguments.isNullOrEmpty()) return emptyMap()
            val props = extractSchemaProperties(inputSchemaJson)
            return if (props.isEmpty()) {
                arguments
            } else {
                val out = LinkedHashMap<String, Any?>(arguments.size)
                for ((key, rawVal) in arguments) {
                    val propSpec = props[key]
                    out[key] = if (rawVal is String && propSpec is Map<*, *>) {
                        coerceStringForProperty(rawVal, propSpec as Map<String, Any?>)
                    } else {
                        rawVal
                    }
                }
                out
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun extractSchemaProperties(inputSchemaJson: String?): Map<String, Any?> {
            if (inputSchemaJson == null || inputSchemaJson.trim { it <= ' ' }.isEmpty()) return emptyMap()
            return try {
                val parsed = StrictToolJson.parseBounded(inputSchemaJson, 32_768, 8, 256)
                val props = (parsed as? Map<*, *>)?.get("properties")
                (props as? Map<String, Any?>) ?: emptyMap()
            } catch (_: IllegalArgumentException) {
                // Malformed cached schema — leave raw arguments untouched.
                emptyMap()
            }
        }

        private fun coerceStringForProperty(raw: String, propSpec: Map<String, Any?>): Any {
            val type = primarySchemaType(propSpec)
            val trimmed = raw.trim { it <= ' ' }
            if (type == null || type == "string" || trimmed.isEmpty()) return raw
            return when (type) {
                "boolean" -> parseBooleanOrRaw(trimmed, raw)
                "integer" -> parseLongOrRaw(trimmed, raw)
                "number" -> parseNumberOrRaw(trimmed, raw)
                "array" -> parseContainerOrRaw(trimmed, raw, '[', ']') { it is List<*> }
                "object" -> parseContainerOrRaw(trimmed, raw, '{', '}') { it is Map<*, *> }
                else -> raw
            }
        }

        private fun parseBooleanOrRaw(trimmed: String, raw: String): Any =
            when {
                trimmed.equals("true", ignoreCase = true) -> true
                trimmed.equals("false", ignoreCase = true) -> false
                else -> raw
            }

        private fun parseLongOrRaw(trimmed: String, raw: String): Any =
            try {
                // Intentionally rejects fractional strings (e.g. "5.0") rather than silently truncating.
                trimmed.toLong()
            } catch (_: NumberFormatException) {
                raw
            }

        private fun parseNumberOrRaw(trimmed: String, raw: String): Any =
            try {
                if (trimmed.indexOf('.') >= 0 || trimmed.indexOf('e') >= 0 || trimmed.indexOf('E') >= 0) {
                    val d = trimmed.toDouble()
                    if (d.isFinite()) d else raw
                } else {
                    trimmed.toLong()
                }
            } catch (_: NumberFormatException) {
                raw
            }

        private fun parseContainerOrRaw(
            trimmed: String,
            raw: String,
            open: Char,
            close: Char,
            predicate: (Any?) -> Boolean,
        ): Any {
            if (!trimmed.startsWith(open) || !trimmed.endsWith(close)) return raw
            return try {
                val parsed = StrictToolJson.parseBounded(trimmed, 65_536, 8, 128)
                if (parsed != null && predicate(parsed)) parsed else raw
            } catch (_: IllegalArgumentException) {
                raw
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun primarySchemaType(propSpec: Map<String, Any?>?): String? {
            if (propSpec == null) return null
            // Pydantic v2 / FastMCP emits Optional[T] as {"anyOf":[{"type":"integer"},{"type":"null"}]}
            // (or "oneOf") without a top-level "type"; pick the first non-null branch type.
            return primaryTypeValue(propSpec["type"]) ?: listOf("anyOf", "oneOf")
                .asSequence()
                .mapNotNull { key -> propSpec[key] as? List<*> }
                .flatten()
                .mapNotNull { branch -> (branch as? Map<String, Any?>)?.get("type") }
                .mapNotNull { typeVal -> primaryTypeValue(typeVal) }
                .firstOrNull()
        }

        private fun primaryTypeValue(typeObj: Any?): String? =
            when (typeObj) {
                is String -> normalizeTypeName(typeObj)
                is List<*> -> typeObj.asSequence()
                    .filterIsInstance<String>()
                    .mapNotNull { normalizeTypeName(it) }
                    .firstOrNull()
                else -> null
            }

        private fun normalizeTypeName(raw: String): String? {
            val s = raw.trim { it <= ' ' }.lowercase(Locale.ROOT)
            return if (s.isEmpty() || s == "null") null else s
        }
    }
}
