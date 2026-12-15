package com.notcherry.lfm3pocket

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.Locale

/** Configuration and cached tool definitions for one MCP Streamable HTTP server. */
@Suppress("LongParameterList")
class McpServerConfig(
    id: String?,
    label: String?,
    url: String?,
    bearerToken: String?,
    @JvmField val enabled: Boolean,
    @JvmField val allowLanHttp: Boolean,
    cachedTools: List<ToolDef>?,
) {
    /** Untrusted MCP tool hints (ADR 0025): may only tighten confirmation, never relax it. */
    class ToolAnnotations(
        @JvmField val destructiveHint: Boolean,
        @JvmField val readOnlyHint: Boolean,
        @JvmField val idempotentHint: Boolean,
        @JvmField val openWorldHint: Boolean,
    ) {
        companion object {
            @JvmField
            val EMPTY = ToolAnnotations(
                destructiveHint = false,
                readOnlyHint = false,
                idempotentHint = false,
                openWorldHint = false,
            )
        }
    }

    class ToolDef @JvmOverloads constructor(
        name: String?,
        description: String?,
        parameterKeys: List<String>?,
        inputSchemaJson: String?,
        annotations: ToolAnnotations? = ToolAnnotations.EMPTY,
    ) {
        @JvmField
        val name: String = name?.trim { it <= ' ' } ?: ""

        @JvmField
        val description: String = description?.trim { it <= ' ' } ?: ""

        @JvmField
        val parameterKeys: List<String> =
            if (parameterKeys == null) emptyList() else Collections.unmodifiableList(ArrayList(parameterKeys))

        @JvmField
        val inputSchemaJson: String =
            if (inputSchemaJson == null || inputSchemaJson.trim { it <= ' ' }.isEmpty()) {
                DEFAULT_INPUT_SCHEMA
            } else {
                inputSchemaJson.trim { it <= ' ' }
            }

        @JvmField
        val annotations: ToolAnnotations = annotations ?: ToolAnnotations.EMPTY
    }

    @JvmField
    val id: String

    @JvmField
    val label: String

    @JvmField
    val url: String

    @JvmField
    val bearerToken: String

    @JvmField
    val cachedTools: List<ToolDef>

    init {
        val cleanId = CustomShortcut.sanitizeId(id)
        require(cleanId.isNotEmpty()) { "Server id must contain letters or digits" }
        val err = McpEndpointPolicy.validationError(url, allowLanHttp)
        require(err == null) { err ?: "Invalid MCP server URL" }
        this.id = cleanId
        this.label = if (label == null || label.trim { it <= ' ' }.isEmpty()) cleanId else label.trim { it <= ' ' }
        this.url = url?.trim { it <= ' ' } ?: ""
        this.bearerToken = bearerToken?.trim { it <= ' ' } ?: ""
        this.cachedTools =
            if (cachedTools == null) emptyList() else Collections.unmodifiableList(ArrayList(cachedTools))
    }

    fun withCachedTools(tools: List<ToolDef>?): McpServerConfig =
        McpServerConfig(id, label, url, bearerToken, enabled, allowLanHttp, tools)

    fun withEnabled(nextEnabled: Boolean): McpServerConfig =
        McpServerConfig(id, label, url, bearerToken, nextEnabled, allowLanHttp, cachedTools)

    fun wireNameFor(remoteToolName: String?): String =
        "mcp.$id.${CustomShortcut.sanitizeId(remoteToolName)}"

    fun toToolSpec(def: ToolDef): LfmToolCatalog.ToolSpec {
        val wire = wireNameFor(def.name)
        val desc = "[$label] ${def.description.ifEmpty { def.name }}"
        val schema = "{\"name\":\"${CustomShortcut.escapeJson(wire)}\"" +
            ",\"defer_loading\":true,\"description\":\"${CustomShortcut.escapeJson(desc)}\"" +
            ",\"parameters\":${def.inputSchemaJson}}"
        val keywords = "$id $label ${def.name} ${def.description} mcp external tool".lowercase(Locale.ROOT)
        return LfmToolCatalog.ToolSpec(wire, schema, def.parameterKeys, keywords, true) { true }
    }

    @Serializable
    private data class StoredToolDto(
        val name: String = "",
        val description: String = "",
        val schema: String = "",
        val destructiveHint: Boolean = false,
        val readOnlyHint: Boolean = false,
        val idempotentHint: Boolean = false,
        val openWorldHint: Boolean = false,
        val keys: List<String> = emptyList(),
    )

    @Serializable
    private data class StoredServerDto(
        val id: String = "",
        val label: String = "",
        val url: String = "",
        val token: String = "",
        val enabled: Boolean = false,
        val allowLanHttp: Boolean = false,
        val tools: List<StoredToolDto> = emptyList(),
    )

    companion object {
        private const val DEFAULT_INPUT_SCHEMA = "{\"type\":\"object\",\"properties\":{}}"
        private const val MAX_SERIALIZED_BYTES = 262_144

        private val wireJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        @JvmStatic
        fun serializeList(servers: List<McpServerConfig>?): String {
            if (servers.isNullOrEmpty()) return "[]"
            val dtos = servers.map { s ->
                StoredServerDto(
                    id = s.id,
                    label = s.label,
                    url = s.url,
                    token = s.bearerToken,
                    enabled = s.enabled,
                    allowLanHttp = s.allowLanHttp,
                    tools = s.cachedTools.map { d ->
                        StoredToolDto(
                            name = d.name,
                            description = d.description,
                            schema = d.inputSchemaJson,
                            destructiveHint = d.annotations.destructiveHint,
                            readOnlyHint = d.annotations.readOnlyHint,
                            idempotentHint = d.annotations.idempotentHint,
                            openWorldHint = d.annotations.openWorldHint,
                            keys = d.parameterKeys,
                        )
                    },
                )
            }
            return wireJson.encodeToString(dtos)
        }

        @JvmStatic
        @Suppress("TooGenericExceptionCaught")
        fun deserializeList(json: String?): List<McpServerConfig> {
            if (json == null || json.length > MAX_SERIALIZED_BYTES || json.trim { it <= ' ' }.isEmpty()) {
                return emptyList()
            }
            return try {
                val dtos = wireJson.decodeFromString<List<StoredServerDto>>(json)
                dtos.mapNotNull { dto -> toDomainOrNull(dto) }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun toDomainOrNull(dto: StoredServerDto): McpServerConfig? {
            val tools = dto.tools.mapNotNull { t ->
                if (t.name.isEmpty()) {
                    null
                } else {
                    ToolDef(
                        name = t.name,
                        description = t.description,
                        parameterKeys = t.keys.filter { it.isNotEmpty() },
                        inputSchemaJson = t.schema,
                        annotations = ToolAnnotations(
                            destructiveHint = t.destructiveHint,
                            readOnlyHint = t.readOnlyHint,
                            idempotentHint = t.idempotentHint,
                            openWorldHint = t.openWorldHint,
                        ),
                    )
                }
            }
            return try {
                McpServerConfig(
                    id = dto.id,
                    label = dto.label,
                    url = dto.url,
                    bearerToken = dto.token,
                    enabled = dto.enabled,
                    allowLanHttp = dto.allowLanHttp,
                    cachedTools = tools,
                )
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
