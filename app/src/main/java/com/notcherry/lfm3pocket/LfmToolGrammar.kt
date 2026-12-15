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
 * the grammar constrains function names and parameter keys.
 */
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
            " | \"</paramet\" [^e] | \"</paramete\" [^r] | \"</parameter\" [^>] )*\n"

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
            appendToolRule(rules, ruleName, name, tool.parameterKeys)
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
        keys: List<String?>?,
    ) {
        rules.append(ruleName).append(" ::= \"<function=")
            .append(escapeGbnfLiteral(name)).append(">\" ws")
        if (!keys.isNullOrEmpty()) {
            rules.append(" (")
            var pCount = 0
            for (key in keys) {
                if (key == null || !isSafeIdentifier(key)) continue
                if (pCount > 0) rules.append(" | ")
                rules.append("\"<parameter=").append(escapeGbnfLiteral(key))
                    .append(">\" param-value \"</parameter>\" ws")
                pCount++
            }
            if (pCount > 0) {
                rules.append(")*")
            } else {
                // Remove trailing " ("
                rules.setLength(rules.length - 2)
            }
        }
        rules.append(" \"</function>\"\n")
    }

    private fun isSafeIdentifier(value: String): Boolean {
        if (value.isEmpty() || value.length > 80) return false
        return value.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '.'
        }
    }

    private fun escapeGbnfLiteral(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
