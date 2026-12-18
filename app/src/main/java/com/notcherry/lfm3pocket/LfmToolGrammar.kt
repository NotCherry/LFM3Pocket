package com.notcherry.lfm3pocket

/**
 * Generates compact `llama.cpp` GBNF grammars for Liquid AI LFM3 native XML tool calls:
 * ```
 * <tool_call>
 * <function=TOOL_NAME>
 * <parameter=KEY>VALUE</parameter>
 * </function>
 * </tool_call>
 * ```
 *
 * Intended for use with `llama_sampler_init_grammar_lazy_patterns` using [LAZY_TRIGGER_PATTERN]:
 * normal prose runs unconstrained at full speed, and the moment LFM3 emits `<tool_call>`,
 * the grammar constrains function names, parameter keys, and — when the tool carries a
 * parseable JSON Schema in `schemaJson` — parameter order, required parameters (exactly
 * once), enum values, and integer/number/boolean value shapes. Tools whose schema cannot
 * be parsed (some MCP/shortcut specs) fall back to the previous keys-only grammar, so
 * this never regresses a tool that worked before.
 */
@Suppress("TooManyFunctions") // Grammar builder + flat schema reader.
object LfmToolGrammar {
    /**
     * ECMAScript regex searched inside generated output by `llama_grammar_trigger_pattern::find`;
     * capture group 1 feeds `<tool_call>` directly into the `root` grammar symbol.
     *
     * Do NOT prefix with `[\s\S]*?` — `llama.cpp` uses `std::regex_search`
     * (unless anchored with `^...$`), so a leading wildcard causes O(N^2)-per-token
     * backtracking and Android `libc++` regex stack exhaustion.
     */
    const val LAZY_TRIGGER_PATTERN = "(<tool_call>)"
    const val ROOT_SYMBOL = "root"

    private const val PARAM_VALUE_RULE =
        "param-value ::= ( [^<] | \"<\" [^/] | \"</\" [^p] | \"</p\" [^a] | \"</pa\" [^r]" +
            " | \"</par\" [^a] | \"</para\" [^m] | \"</param\" [^e] | \"</parame\" [^t]" +
            " | \"</paramet\" [^e] | \"</paramete\" [^r] | \"</parameter\" [^>] )*\n" +
            "param-integer ::= \"-\"? [0-9]+\n" +
            "param-number ::= \"-\"? [0-9]+ (\".\" [0-9]+)? ([eE] [-+]? [0-9]+)?\n" +
            "param-boolean ::= \"true\" | \"false\"\n"

    private data class ParamSchema(
        val key: String,
        val type: String?,
        val enumValues: List<String>,
        val required: Boolean,
    )

    /**
     * Builds a valid GBNF grammar constraining tool calls to the provided active tool definitions.
     * Returns an empty string if [tools] is null or empty.
     */
    @JvmStatic
    fun build(tools: Collection<LfmToolCatalog.ToolSpec?>?): String {
        if (tools.isNullOrEmpty()) return ""
        val rootAlts = StringBuilder()
        val rules = StringBuilder()
        var idx = 0
        for (tool in tools) {
            val name = tool?.name
            if (name.isNullOrEmpty() || !isSafeIdentifier(name)) continue
            val ruleName = "tool-${idx++}"
            if (rootAlts.isNotEmpty()) rootAlts.append(" | ")
            rootAlts.append(ruleName)
            appendToolRule(rules, ruleName, name, tool)
        }
        return if (idx == 0) {
            ""
        } else {
            StringBuilder(1024)
                .append("root ::= \"<tool_call>\" ws ( ").append(rootAlts).append(" ) ws \"</tool_call>\"\n")
                .append(rules)
                .append(PARAM_VALUE_RULE)
                .append("ws ::= [ \\t\\n\\r]*\n")
                .toString()
        }
    }

    private fun appendToolRule(
        rules: StringBuilder,
        ruleName: String,
        name: String,
        tool: LfmToolCatalog.ToolSpec,
    ) {
        rules.append(ruleName).append(" ::= \"<function=")
            .append(escapeGbnfLiteral(name)).append(">\" ws")
        val schema = parseSchema(tool.schemaJson)
        if (schema != null) {
            appendSchemaParams(rules, schema, tool.parameterKeys)
        } else {
            appendKeysOnlyParams(rules, tool.parameterKeys)
        }
        rules.append(" \"</function>\"\n")
    }

    /** Ordered schema parameters: required exactly once, optional at most once. */
    private fun appendSchemaParams(
        rules: StringBuilder,
        schema: List<ParamSchema>,
        parameterKeys: List<String>,
    ) {
        val seen = HashSet<String>()
        for (param in schema) {
            if (!isSafeIdentifier(param.key) || !seen.add(param.key)) continue
            rules.append(" ")
            if (!param.required) rules.append("(")
            appendParamElement(rules, param.key, valueRule(param))
            if (!param.required) rules.append(")?")
        }
        // Keys the runtime accepts but the schema does not declare (e.g. create_event
        // calendar_id) stay available as optional free-text parameters at the end.
        for (key in parameterKeys) {
            if (!isSafeIdentifier(key) || !seen.add(key)) continue
            rules.append(" (")
            appendParamElement(rules, key, "param-value")
            rules.append(")?")
        }
    }

    private fun appendKeysOnlyParams(rules: StringBuilder, keys: List<String?>?) {
        if (keys.isNullOrEmpty()) return
        val safe = keys.filterNotNull().filter { isSafeIdentifier(it) }.distinct()
        if (safe.isEmpty()) return
        rules.append(" (")
        safe.forEachIndexed { i, key ->
            if (i > 0) rules.append(" | ")
            appendParamElement(rules, key, "param-value")
        }
        rules.append(")*")
    }

    private fun appendParamElement(rules: StringBuilder, key: String, value: String) {
        rules.append("\"<parameter=").append(escapeGbnfLiteral(key))
            .append(">\" ").append(value).append(" \"</parameter>\" ws")
    }

    private fun valueRule(param: ParamSchema): String {
        val safeEnum = param.enumValues.filter { isSafeEnumValue(it) }
        if (safeEnum.isNotEmpty() && safeEnum.size == param.enumValues.size) {
            return safeEnum.joinToString(" | ", prefix = "( ", postfix = " )") {
                "\"" + escapeGbnfLiteral(it) + "\""
            }
        }
        return when (param.type) {
            "integer" -> "param-integer"
            "number" -> "param-number"
            "boolean" -> "param-boolean"
            else -> "param-value"
        }
    }

    private fun isSafeEnumValue(value: String): Boolean =
        value.isNotEmpty() && value.length <= 80 &&
            value.none { it == '<' || it == '"' || it == '\\' || it < ' ' }

    /**
     * Minimal JSON Schema reader for the flat object schemas Hanami tools carry:
     * `parameters.properties` (ordered) plus `parameters.required`. Returns null when
     * the shape is not recognized, which selects the keys-only fallback. Deliberately
     * avoids org.json so JVM unit tests exercise the real parser.
     */
    @Suppress("ReturnCount") // Guard returns for malformed schemas.
    private fun parseSchema(schemaJson: String?): List<ParamSchema>? {
        if (schemaJson.isNullOrBlank()) return null
        val propertiesBody = objectBodyAfter(schemaJson, "\"properties\"") ?: return null
        val required = stringArrayAfter(schemaJson, "\"required\"").toHashSet()
        val params = ArrayList<ParamSchema>()
        for ((key, body) in topLevelEntries(propertiesBody)) {
            val type = Regex("\"type\"\\s*:\\s*\"([a-z]+)\"").find(body)?.groupValues?.get(1)
            val enumValues = stringArrayAfter(body, "\"enum\"")
            params.add(ParamSchema(key, type, enumValues, key in required))
        }
        // A required key missing from properties means we misread the schema.
        if (!params.map { it.key }.containsAll(required)) return null
        return params
    }

    /** Body (without braces) of the JSON object following [marker], or null. */
    @Suppress("ReturnCount") // Guard returns for malformed schemas.
    private fun objectBodyAfter(json: String, marker: String): String? {
        val markerAt = json.indexOf(marker)
        if (markerAt < 0) return null
        val open = json.indexOf('{', markerAt + marker.length)
        if (open < 0) return null
        val close = matchingClose(json, open, '{', '}') ?: return null
        return json.substring(open + 1, close)
    }

    @Suppress("ReturnCount") // Guard returns for malformed schemas.
    private fun stringArrayAfter(json: String, marker: String): List<String> {
        val markerAt = json.indexOf(marker)
        if (markerAt < 0) return emptyList()
        val open = json.indexOf('[', markerAt + marker.length)
        if (open < 0) return emptyList()
        val close = matchingClose(json, open, '[', ']') ?: return emptyList()
        return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
            .findAll(json.substring(open + 1, close))
            .map { unescapeJson(it.groupValues[1]) }
            .toList()
    }

    /** Top-level `"key": { ... }` entries of a JSON object body, in order. */
    @Suppress("LoopWithTooManyJumpStatements") // Single-pass JSON scanner.
    private fun topLevelEntries(body: String): List<Pair<String, String>> {
        val entries = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < body.length) {
            if (body[i] != '"') {
                i++
                continue
            }
            val keyEnd = stringEnd(body, i) ?: break
            val key = unescapeJson(body.substring(i + 1, keyEnd))
            var j = keyEnd + 1
            while (j < body.length && (body[j].isWhitespace() || body[j] == ':')) j++
            if (j < body.length && body[j] == '{') {
                val close = matchingClose(body, j, '{', '}') ?: break
                entries.add(key to body.substring(j + 1, close))
                i = close + 1
            } else {
                i = keyEnd + 1
            }
        }
        return entries
    }

    @Suppress("ReturnCount") // Guard returns for malformed schemas.
    private fun matchingClose(json: String, open: Int, openChar: Char, closeChar: Char): Int? {
        var depth = 0
        var i = open
        while (i < json.length) {
            when (json[i]) {
                '"' -> i = (stringEnd(json, i) ?: return null)
                openChar -> depth++
                closeChar -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return null
    }

    /** Index of the closing quote of the JSON string starting at [start]. */
    private fun stringEnd(json: String, start: Int): Int? {
        var i = start + 1
        while (i < json.length) {
            when (json[i]) {
                '\\' -> i++
                '"' -> return i
            }
            i++
        }
        return null
    }

    private fun unescapeJson(value: String): String =
        value.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\/", "/")

    private fun isSafeIdentifier(value: String): Boolean {
        if (value.isEmpty() || value.length > 80) return false
        return value.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '.'
        }
    }

    private fun escapeGbnfLiteral(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
