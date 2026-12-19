package com.notcherry.lfm3pocket

import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern

/**
 * Turns an assistant reply into an allowlisted tool proposal.
 *
 * Supports:
 * 1. Liquid AI LFM3 native XML tool calls
 *    (`<tool_call><function=...><parameter=...>...</parameter></function></tool_call>`)
 * 2. Liquid AI LFM2 / LFM2.5 Pythonic tool calls (`<|tool_call_start|>[func(arg="val")]<|tool_call_end|>`)
 * 3. Whole-message or single fenced `json` tool objects (`{"tool":"...","arguments":{...}}`)
 *
 * Prose around a bare JSON fragment is still ignored so the model cannot smuggle an action
 * inside a paragraph. Authorization always goes through [ToolCoordinator] as
 * `MODEL_PROPOSAL`.
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves existing Java static API.
object ModelToolBridge {
    private val XML_TOOL_CALL: Pattern =
        Pattern.compile("(?s)<tool_call>\\s*(.*?)\\s*</tool_call>")
    private val XML_FUNCTION: Pattern =
        Pattern.compile("(?s)<function=([^>\\s]+)>\\s*(.*?)\\s*</function>")
    private val XML_PARAMETER: Pattern =
        Pattern.compile("(?s)<parameter=([^>\\s]+)>\\s*(.*?)\\s*</parameter>")
    private val LFM2_TOOL_CALL: Pattern =
        Pattern.compile("(?s)<\\|tool_call_start\\|>\\s*(.*?)\\s*<\\|tool_call_end\\|>")
    private val PYTHONIC_CALL: Pattern =
        Pattern.compile("(?s)^\\[?\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\((.*)\\)\\s*\\]?$")

    class ExtractedCall internal constructor(
        @JvmField val toolName: String,
        @JvmField val arguments: Map<String, @JvmSuppressWildcards Any?>,
        @JvmField val rawBlock: String,
    )

    @JvmStatic
    fun extractToolJson(assistantText: String?): String? {
        if (assistantText == null) return null
        // Java String.trim() removes chars <= ' '; Kotlin trim() would also remove other whitespace.
        val trimmed = assistantText.trim { it <= ' ' }
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val fence = trimmed.indexOf("```")
        if (fence < 0) return null
        val langEnd = trimmed.indexOf('\n', fence + 3)
        if (langEnd < 0) return null
        val lang = trimmed.substring(fence + 3, langEnd).trim { it <= ' ' }.lowercase(Locale.ROOT)
        if (lang.isNotEmpty() && lang != "json") return null
        val close = trimmed.indexOf("```", langEnd + 1)
        if (close < 0) return null
        val block = trimmed.substring(langEnd + 1, close).trim { it <= ' ' }
        if (block.startsWith("{") && block.endsWith("}")) return block
        return null
    }

    /** Extracts a structured LFM3 XML or LFM2 Pythonic tool call when present, otherwise null. */
    @JvmStatic
    fun extractStructuredCall(assistantText: String?): ExtractedCall? {
        if (assistantText.isNullOrEmpty()) return null

        val xmlBlock = XML_TOOL_CALL.matcher(assistantText)
        if (xmlBlock.find()) {
            val inner = xmlBlock.group(1)
            val fromXml = parseXmlFunction(inner, xmlBlock.group(0))
            if (fromXml != null) return fromXml
            // Some templates wrap a JSON object inside <tool_call>{...}</tool_call>.
            val trimmedInner = inner.trim { it <= ' ' }
            if (trimmedInner.startsWith("{") && trimmedInner.endsWith("}")) {
                return parseJsonNameArgs(trimmedInner, xmlBlock.group(0))
            }
        }

        val bareFn = XML_FUNCTION.matcher(assistantText)
        if (bareFn.find()) {
            return parseXmlFunction(bareFn.group(0), bareFn.group(0))
        }

        val lfm2 = LFM2_TOOL_CALL.matcher(assistantText)
        if (lfm2.find()) {
            val body = lfm2.group(1).trim { it <= ' ' }
            if (body.startsWith("{") && body.endsWith("}")) {
                return parseJsonNameArgs(body, lfm2.group(0))
            }
            return parsePythonicCall(body, lfm2.group(0))
        }
        return null
    }

    /** True when the reply contains any explicit tool-call syntax (valid or malformed). */
    @JvmStatic
    fun containsToolMarkup(assistantText: String?): Boolean {
        if (assistantText.isNullOrEmpty()) return false
        return assistantText.contains("<tool_call>") ||
            assistantText.contains("<function=") ||
            assistantText.contains("<|tool_call_start|>")
    }

    /**
     * Strips raw LFM3 XML / LFM2 Pythonic tool-call markup (including unclosed blocks during
     * streaming) so users never see raw protocol tags in chat bubbles.
     */
    @JvmStatic
    fun stripToolCallMarkup(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var work = XML_TOOL_CALL.matcher(text).replaceAll("")
        work = XML_FUNCTION.matcher(work).replaceAll("")
        work = XML_PARAMETER.matcher(work).replaceAll("")
        work = LFM2_TOOL_CALL.matcher(work).replaceAll("")
        val openXml = work.indexOf("<tool_call>")
        if (openXml >= 0) work = work.substring(0, openXml)
        val openFn = work.indexOf("<function=")
        if (openFn >= 0) work = work.substring(0, openFn)
        val openLfm2 = work.indexOf("<|tool_call_start|>")
        if (openLfm2 >= 0) work = work.substring(0, openLfm2)
        val openParam = work.indexOf("<parameter=")
        if (openParam >= 0) work = work.substring(0, openParam)
        return work.replace("</tool_call>", "")
            .replace("</function>", "")
            .replace("</parameter>", "")
            .replace("<|tool_call_end|>", "")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim { it <= ' ' }
    }

    /**
     * Parses a tool call from assistant text using LFM3 XML, LFM2 Pythonic, or legacy JSON.
     *
     * @return null if the text contains no tool call; otherwise a [ToolRegistry.Parsed]
     *     (which may be invalid so an agent loop can feed the validation error back to the model).
     */
    @JvmStatic
    fun parseFromAssistant(registry: ToolRegistry?, assistantText: String?): ToolRegistry.Parsed? {
        if (registry == null || assistantText == null || assistantText.trim { it <= ' ' }.isEmpty()) return null
        val structured = extractStructuredCall(assistantText)
        if (structured != null) {
            return registry.parseCall(structured.toolName, structured.arguments)
        }
        val json = extractToolJson(assistantText) ?: return null
        return registry.parse(json)
    }

    /**
     * @return a coordinator outcome when the reply was a valid tool call, otherwise null
     *     when there was nothing to propose (not an error).
     */
    @JvmStatic
    fun proposeFromAssistant(
        registry: ToolRegistry?,
        coordinator: ToolCoordinator?,
        assistantText: String?,
    ): ToolCoordinator.Outcome? {
        val parsed = parseFromAssistant(registry, assistantText)
        // Invalid or unknown tools stay inert. They never reach a handler.
        if (parsed == null || !parsed.isValid()) return null
        // Java dereferenced coordinator here (NPE when null and the call was valid);
        // a null coordinator with nothing to propose above still returns null.
        val target = coordinator ?: throw NullPointerException()
        return target.propose(parsed.request, ToolCoordinator.Source.MODEL_PROPOSAL)
    }

    private fun parseXmlFunction(text: String, rawBlock: String): ExtractedCall? {
        val fn = XML_FUNCTION.matcher(text)
        if (!fn.find()) return null
        val toolName = fn.group(1).trim { it <= ' ' }
        val paramsBody = fn.group(2)
        val args = LinkedHashMap<String, Any?>()
        val param = XML_PARAMETER.matcher(paramsBody)
        while (param.find()) {
            val key = param.group(1).trim { it <= ' ' }
            val rawVal = param.group(2).trim { it <= ' ' }
            args[key] = coerceTypedParameter(toolName, key, rawVal)
        }
        return ExtractedCall(toolName, args, rawBlock)
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseJsonNameArgs(json: String, rawBlock: String): ExtractedCall? {
        try {
            val parsed = StrictToolJson.parse(json)
            if (parsed !is Map<*, *>) return null
            val obj = parsed as Map<String, Any?>
            val tool = if (obj.containsKey("tool")) obj["tool"] else obj["name"]
            val args = obj["arguments"]
            if (tool !is String) return null
            val map: MutableMap<String, Any?> = if (args is Map<*, *>) {
                LinkedHashMap(args as Map<String, Any?>)
            } else {
                LinkedHashMap()
            }
            return ExtractedCall(tool, map, rawBlock)
        } catch (_: IllegalArgumentException) {
            return null
        }
    }

    private fun parsePythonicCall(body: String, rawBlock: String): ExtractedCall? {
        val m = PYTHONIC_CALL.matcher(body.trim { it <= ' ' })
        if (!m.matches()) return null
        val toolName = m.group(1).trim { it <= ' ' }
        val argString = m.group(2).trim { it <= ' ' }
        val args = LinkedHashMap<String, Any?>()
        if (argString.isNotEmpty()) {
            val pairs = splitTopLevelCommas(argString)
            for (pair in pairs) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).trim { it <= ' ' }
                val rawVal = unquotePythonValue(pair.substring(eq + 1).trim { it <= ' ' })
                args[key] = coerceTypedParameter(toolName, key, rawVal)
            }
        }
        return ExtractedCall(toolName, args, rawBlock)
    }

    private fun splitTopLevelCommas(input: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote = '\u0000'
        var depth = 0
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (quote != '\u0000') {
                cur.append(c)
                if (c == '\\' && i + 1 < input.length) {
                    i++
                    cur.append(input[i])
                } else if (c == quote) {
                    quote = '\u0000'
                }
            } else if (c == '"' || c == '\'') {
                quote = c
                cur.append(c)
            } else if (c == '[' || c == '{' || c == '(') {
                depth++
                cur.append(c)
            } else if (c == ']' || c == '}' || c == ')') {
                if (depth > 0) depth--
                cur.append(c)
            } else if (c == ',' && depth == 0) {
                out.add(cur.toString().trim { it <= ' ' })
                cur.setLength(0)
            } else {
                cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) out.add(cur.toString().trim { it <= ' ' })
        return out
    }

    private fun unquotePythonValue(value: String): String {
        if (value.length >= 2) {
            val first = value[0]
            val last = value[value.length - 1]
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                val inner = value.substring(1, value.length - 1)
                return inner.replace("\\n", "\n").replace("\\t", "\t")
                    .replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
            }
        }
        return value
    }

    /**
     * Converts XML/Pythonic string parameter values into the strict Java types expected by
     * [ToolRegistry.parseCall] based on parameter name.
     */
    @Suppress("UNUSED_PARAMETER") // toolName preserved from the Java signature.
    private fun coerceTypedParameter(toolName: String, key: String, raw: String?): Any {
        if (raw == null) return ""
        if (key == "on" || key == "all_day") {
            if (raw.equals("true", ignoreCase = true)) return true
            if (raw.equals("false", ignoreCase = true)) return false
            return raw
        }
        if (key == "seconds" || key == "hour" || key == "minute" ||
            key == "percent" || key == "limit" || key == "duration_minutes" ||
            key == "max_depth" || key == "start_line" || key == "max_lines" ||
            key.endsWith("_epoch_sec")
        ) {
            try {
                return java.lang.Long.parseLong(raw.trim { it <= ' ' })
            } catch (_: NumberFormatException) {
                return raw
            }
        }
        if (key == "value" || key == "latitude" || key == "longitude") {
            try {
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                    return java.lang.Double.parseDouble(raw.trim { it <= ' ' })
                }
                return java.lang.Long.parseLong(raw.trim { it <= ' ' })
            } catch (_: NumberFormatException) {
                return raw
            }
        }
        if (key == "days" && raw.startsWith("[") && raw.endsWith("]")) {
            try {
                val parsed = StrictToolJson.parse(raw)
                if (parsed is List<*>) return parsed
            } catch (_: IllegalArgumentException) {
                // Fall through; validator will reject cleanly.
            }
        }
        return raw
    }
}
