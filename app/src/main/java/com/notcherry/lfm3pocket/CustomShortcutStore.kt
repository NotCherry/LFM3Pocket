package com.notcherry.lfm3pocket

import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Persists user-defined offline local shortcuts and exposes them as an [ExternalToolProvider].
 * Uses pure-Java JSON serialization so all persistence and dispatch logic runs in JVM unit tests.
 */
class CustomShortcutStore(
    readJson: Supplier<String>?,
    writeJson: Consumer<String>?,
    launcher: UriLauncher?,
) : ExternalToolProvider {
    private val readJson: Supplier<String>
    private val writeJson: Consumer<String>
    private val launcher: UriLauncher
    fun interface UriLauncher {
        @Throws(Exception::class)
        fun launch(renderedUri: String, optionalPackageName: String)
    }

    init {
        require(readJson != null && writeJson != null && launcher != null) {
            "Missing shortcut store dependencies"
        }
        this.readJson = readJson
        this.writeJson = writeJson
        this.launcher = launcher
    }

    fun list(): List<CustomShortcut> = deserialize(readJson.get())

    fun addOrReplace(shortcut: CustomShortcut?) {
        require(shortcut != null) { "shortcut is required" }
        val current = ArrayList(list())
        current.removeIf { it.id == shortcut.id }
        check(current.size < 32) { "Maximum of 32 custom shortcuts reached" }
        current.add(shortcut)
        writeJson.accept(serialize(current))
    }

    fun remove(id: String?): Boolean {
        val current = ArrayList(list())
        val removed = current.removeIf { it.id == id }
        if (removed) writeJson.accept(serialize(current))
        return removed
    }

    fun findByWireName(wireName: String?): CustomShortcut? {
        if (wireName == null || !wireName.startsWith("shortcut.")) return null
        return list().firstOrNull { wireName == it.wireName() }
    }

    override fun providerId(): String = "shortcut"

    override fun discoverTools(): List<LfmToolCatalog.ToolSpec> = list().map { it.toToolSpec() }

    override fun supportsTool(toolWireName: String?): Boolean = findByWireName(toolWireName) != null

    override fun formatForDisplay(
        toolWireName: String?,
        arguments: Map<String, Any?>?,
    ): String {
        val s = findByWireName(toolWireName)
            ?: return "Run shortcut\nTool: $toolWireName"
        val out = StringBuilder("Run local shortcut: ").append(s.label)
        if (s.packageName.isNotEmpty()) out.append("\nApp: ").append(s.packageName)
        try {
            val uri = s.renderUri(arguments)
            out.append("\nURI: ").append(if (uri.length > 220) uri.substring(0, 217) + "…" else uri)
        } catch (e: IllegalArgumentException) {
            out.append("\nTemplate: ").append(s.uriTemplate)
        }
        return out.toString()
    }

    override fun execute(
        toolWireName: String?,
        arguments: Map<String, Any?>?,
    ): AndroidActionExecutor.ActionResult {
        val s = findByWireName(toolWireName)
            ?: return AndroidActionExecutor.ActionResult(
                false,
                "UNKNOWN_SHORTCUT",
                "That custom shortcut is no longer configured.",
            )
        return try {
            val uri = s.renderUri(arguments)
            launcher.launch(uri, s.packageName)
            AndroidActionExecutor.ActionResult(
                true,
                "SHORTCUT_LAUNCHED",
                "Opened local shortcut \"${s.label}\".",
            )
        } catch (e: IllegalArgumentException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            AndroidActionExecutor.ActionResult(
                false,
                "SHORTCUT_FAILED",
                "Could not open shortcut \"${s.label}\": $msg",
            )
        }
    }

    companion object {
        @JvmStatic
        fun serialize(shortcuts: List<CustomShortcut>?): String {
            if (shortcuts.isNullOrEmpty()) return "[]"
            val sb = StringBuilder("[")
            for ((i, s) in shortcuts.withIndex()) {
                if (i > 0) sb.append(',')
                sb.append("{\"id\":\"").append(CustomShortcut.escapeJson(s.id))
                    .append("\",\"label\":\"").append(CustomShortcut.escapeJson(s.label))
                    .append("\",\"description\":\"").append(CustomShortcut.escapeJson(s.description))
                    .append("\",\"uri\":\"").append(CustomShortcut.escapeJson(s.uriTemplate))
                    .append("\",\"package\":\"").append(CustomShortcut.escapeJson(s.packageName))
                    .append("\"}")
            }
            sb.append(']')
            return sb.toString()
        }

        @JvmStatic
        @Suppress("UNCHECKED_CAST")
        fun deserialize(json: String?): List<CustomShortcut> {
            if (json == null || json.trim { it <= ' ' }.isEmpty()) return emptyList()
            return try {
                val parsed = StrictToolJson.parse(json)
                if (parsed !is List<*>) return emptyList()
                val out = ArrayList<CustomShortcut>()
                for (item in parsed) {
                    if (item !is Map<*, *>) continue
                    val m = item as Map<String, Any?>
                    try {
                        out.add(
                            CustomShortcut(
                                str(m["id"]),
                                str(m["label"]),
                                str(m["description"]),
                                str(m["uri"]),
                                str(m["package"]),
                            ),
                        )
                    } catch (ignored: IllegalArgumentException) {
                        // Skip invalid persisted shortcuts, same as Java version.
                    }
                }
                out
            } catch (e: RuntimeException) {
                emptyList()
            }
        }

        private fun str(value: Any?): String = value as? String ?: ""
    }
}
