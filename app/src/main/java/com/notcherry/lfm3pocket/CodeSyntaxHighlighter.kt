package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Pure-Kotlin offline syntax tokenizer, JSON pretty-printer, and tab normalizer.
 * Zero Android/Compose dependencies; safe O(N) scanning with bounded length.
 */
enum class SyntaxTokenKind {
    PLAIN,
    KEYWORD,
    STRING,
    NUMBER,
    COMMENT,
    TYPE,
    FUNCTION,
    ANNOTATION,
    DIFF_ADD,
    DIFF_REMOVE,
    DIFF_HUNK,
}

data class SyntaxSpan(val start: Int, val end: Int, val kind: SyntaxTokenKind)

object CodeSyntaxHighlighter {
    private const val MAX_HIGHLIGHT_CHARS = 40_000
    private const val MAX_JSON_PRETTY_CHARS = 32_768

    private val LANGUAGE_ALIASES: Map<String, String> = mapOf(
        "kt" to "Kotlin",
        "kts" to "Kotlin",
        "kotlin" to "Kotlin",
        "java" to "Java",
        "py" to "Python",
        "python" to "Python",
        "python3" to "Python",
        "py3" to "Python",
        "js" to "JavaScript",
        "mjs" to "JavaScript",
        "cjs" to "JavaScript",
        "javascript" to "JavaScript",
        "node" to "JavaScript",
        "jsx" to "JSX",
        "ts" to "TypeScript",
        "mts" to "TypeScript",
        "typescript" to "TypeScript",
        "tsx" to "TSX",
        "sh" to "Bash",
        "bash" to "Bash",
        "zsh" to "Bash",
        "shell" to "Bash",
        "console" to "Bash",
        "fish" to "Bash",
        "c" to "C",
        "h" to "C",
        "cpp" to "C++",
        "c++" to "C++",
        "cc" to "C++",
        "cxx" to "C++",
        "hpp" to "C++",
        "hh" to "C++",
        "rs" to "Rust",
        "rust" to "Rust",
        "go" to "Go",
        "golang" to "Go",
        "cs" to "C#",
        "csharp" to "C#",
        "c#" to "C#",
        "swift" to "Swift",
        "dart" to "Dart",
        "rb" to "Ruby",
        "ruby" to "Ruby",
        "php" to "PHP",
        "lua" to "Lua",
        "json" to "JSON",
        "jsonc" to "JSON",
        "json5" to "JSON",
        "yml" to "YAML",
        "yaml" to "YAML",
        "toml" to "TOML",
        "xml" to "XML",
        "svg" to "XML",
        "plist" to "XML",
        "html" to "HTML",
        "htm" to "HTML",
        "css" to "CSS",
        "scss" to "CSS",
        "sass" to "CSS",
        "less" to "CSS",
        "sql" to "SQL",
        "sqlite" to "SQL",
        "postgres" to "SQL",
        "postgresql" to "SQL",
        "mysql" to "SQL",
        "diff" to "Diff",
        "patch" to "Diff",
        "md" to "Markdown",
        "markdown" to "Markdown",
        "ini" to "Config",
        "properties" to "Config",
        "conf" to "Config",
        "cfg" to "Config",
        "env" to "Config",
        "dockerfile" to "Dockerfile",
        "docker" to "Dockerfile",
        "gradle" to "Gradle",
        "groovy" to "Gradle",
        "makefile" to "Makefile",
        "make" to "Makefile",
        "cmake" to "CMake",
        "text" to "",
        "txt" to "",
        "plain" to "",
        "plaintext" to "",
    )

    private val COMMON_TYPES = setOf(
        "Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "String",
        "Unit", "Any", "Nothing", "List", "MutableList", "Map", "MutableMap", "Set",
        "MutableSet", "Array", "Pair", "Triple", "Result", "Sequence", "Object",
        "Integer", "Void", "Optional", "Exception", "Throwable", "Error",
        "bool", "int", "float", "str", "bytes", "dict", "list", "set", "tuple",
        "number", "string", "boolean", "void", "any", "unknown", "never", "object",
        "usize", "isize", "i8", "i16", "i32", "i64", "i128", "u8", "u16", "u32", "u64", "u128",
        "f32", "f64", "char", "Vec", "Option", "Box", "Rc", "Arc",
        "size_t", "ssize_t", "int8_t", "int16_t", "int32_t", "int64_t",
        "uint8_t", "uint16_t", "uint32_t", "uint64_t", "auto", "double", "long", "short", "unsigned", "signed",
    )

    private val KEYWORDS_BY_LANG: Map<String, Set<String>> = mapOf(
        "Kotlin" to setOf(
            "package", "import", "class", "interface", "object", "fun", "val", "var", "typealias",
            "data", "sealed", "enum", "annotation", "open", "abstract", "override", "private",
            "protected", "internal", "public", "companion", "const", "lateinit", "by", "inline",
            "reified", "crossinline", "noinline", "suspend", "operator", "infix", "tailrec",
            "if", "else", "when", "for", "while", "do", "in", "is", "as", "return", "break",
            "continue", "throw", "try", "catch", "finally", "this", "super", "null", "true", "false",
            "out", "where", "init", "constructor", "get", "set", "vararg",
        ),
        "Java" to setOf(
            "package", "import", "class", "interface", "enum", "record", "extends", "implements",
            "public", "private", "protected", "static", "final", "abstract", "native", "synchronized",
            "volatile", "transient", "strictfp", "if", "else", "switch", "case", "default", "for",
            "while", "do", "break", "continue", "return", "throw", "throws", "try", "catch", "finally",
            "new", "this", "super", "instanceof", "null", "true", "false", "void", "var", "yield",
            "sealed", "permits", "non-sealed",
        ),
        "Python" to setOf(
            "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
            "elif", "else", "except", "False", "finally", "for", "from", "global", "if", "import",
            "in", "is", "lambda", "None", "nonlocal", "not", "or", "pass", "raise", "return",
            "True", "try", "while", "with", "yield", "match", "case", "self", "cls",
        ),
        "JavaScript" to setOf(
            "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger",
            "default", "delete", "do", "else", "export", "extends", "false", "finally", "for",
            "function", "if", "import", "in", "instanceof", "let", "new", "null", "of", "return",
            "static", "super", "switch", "this", "throw", "true", "try", "typeof", "undefined",
            "var", "void", "while", "with", "yield", "from", "as",
        ),
        "TypeScript" to setOf(
            "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger",
            "default", "delete", "do", "else", "enum", "export", "extends", "false", "finally", "for",
            "function", "if", "implements", "import", "in", "infer", "instanceof", "interface", "is",
            "keyof", "let", "module", "namespace", "new", "null", "of", "override", "private",
            "protected", "public", "readonly", "return", "static", "super", "switch", "this",
            "throw", "true", "try", "type", "typeof", "undefined", "var", "void", "while", "yield",
            "from", "as", "declare", "abstract", "satisfies",
        ),
        "C" to setOf(
            "auto", "break", "case", "char", "const", "continue", "default", "do", "double", "else",
            "enum", "extern", "float", "for", "goto", "if", "inline", "int", "long", "register",
            "restrict", "return", "short", "signed", "sizeof", "static", "struct", "switch",
            "typedef", "union", "unsigned", "void", "volatile", "while", "NULL", "true", "false",
            "bool", "nullptr",
        ),
        "C++" to setOf(
            "alignas", "alignof", "auto", "bool", "break", "case", "catch", "char", "class", "const",
            "constexpr", "consteval", "constinit", "continue", "decltype", "default", "delete", "do",
            "double", "dynamic_cast", "else", "enum", "explicit", "export", "extern", "false", "float",
            "for", "friend", "goto", "if", "inline", "int", "long", "mutable", "namespace", "new",
            "noexcept", "nullptr", "NULL", "operator", "override", "final", "private", "protected",
            "public", "register", "reinterpret_cast", "return", "short", "signed", "sizeof", "static",
            "static_cast", "struct", "switch", "template", "this", "throw", "true", "try", "typedef",
            "typename", "union", "unsigned", "using", "virtual", "void", "volatile", "while",
            "co_await", "co_return", "co_yield", "concept", "requires",
        ),
        "Rust" to setOf(
            "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum",
            "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match", "mod",
            "move", "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super",
            "trait", "true", "type", "unsafe", "use", "where", "while", "Some", "None", "Ok", "Err",
        ),
        "Go" to setOf(
            "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough",
            "for", "func", "go", "goto", "if", "import", "interface", "map", "package", "range",
            "return", "select", "struct", "switch", "type", "var", "true", "false", "nil", "iota",
            "make", "len", "cap", "append", "copy", "delete", "new", "panic", "recover",
        ),
        "C#" to setOf(
            "abstract", "as", "async", "await", "base", "bool", "break", "byte", "case", "catch",
            "char", "class", "const", "continue", "decimal", "default", "delegate", "do", "double",
            "else", "enum", "event", "explicit", "extern", "false", "finally", "fixed", "float",
            "for", "foreach", "get", "goto", "if", "implicit", "in", "int", "interface", "internal",
            "is", "lock", "long", "namespace", "new", "null", "object", "operator", "out", "override",
            "params", "private", "protected", "public", "readonly", "record", "ref", "return", "sealed",
            "set", "short", "sizeof", "static", "string", "struct", "switch", "this", "throw", "true",
            "try", "typeof", "uint", "ulong", "unchecked", "unsafe", "ushort", "using", "var",
            "virtual", "void", "volatile", "while", "yield",
        ),
        "Swift" to setOf(
            "actor", "as", "async", "await", "break", "case", "catch", "class", "continue", "default",
            "defer", "do", "else", "enum", "extension", "false", "for", "func", "guard", "if", "import",
            "in", "init", "inout", "internal", "is", "let", "nil", "open", "operator", "override",
            "private", "protocol", "public", "repeat", "rethrows", "return", "self", "Self", "static",
            "struct", "subscript", "super", "switch", "throw", "throws", "true", "try", "typealias",
            "var", "where", "while",
        ),
        "Dart" to setOf(
            "abstract", "as", "assert", "async", "await", "break", "case", "catch", "class", "const",
            "continue", "default", "deferred", "do", "dynamic", "else", "enum", "export", "extends",
            "extension", "external", "factory", "false", "final", "finally", "for", "get", "if",
            "implements", "import", "in", "is", "late", "library", "mixin", "new", "null", "on",
            "operator", "part", "required", "rethrow", "return", "sealed", "set", "static", "super",
            "switch", "this", "throw", "true", "try", "typedef", "var", "void", "while", "with", "yield",
        ),
        "Ruby" to setOf(
            "alias", "and", "begin", "break", "case", "class", "def", "defined?", "do", "else",
            "elsif", "end", "ensure", "false", "for", "if", "in", "module", "next", "nil", "not",
            "or", "redo", "rescue", "retry", "return", "self", "super", "then", "true", "undef",
            "unless", "until", "when", "while", "yield", "require", "attr_reader", "attr_accessor",
        ),
        "PHP" to setOf(
            "abstract", "and", "array", "as", "break", "callable", "case", "catch", "class", "clone",
            "const", "continue", "declare", "default", "echo", "else", "elseif", "empty", "extends",
            "false", "final", "finally", "fn", "for", "foreach", "function", "global", "if",
            "implements", "include", "instanceof", "interface", "isset", "match", "namespace", "new",
            "null", "or", "private", "protected", "public", "readonly", "require", "return", "static",
            "switch", "throw", "trait", "true", "try", "unset", "use", "var", "while", "yield",
        ),
        "Lua" to setOf(
            "and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if",
            "in", "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while",
        ),
        "Gradle" to setOf(
            "plugins", "dependencies", "android", "buildTypes", "defaultConfig", "repositories",
            "tasks", "implementation", "testImplementation", "androidTestImplementation", "ksp",
            "def", "if", "else", "for", "in", "return", "true", "false", "null", "new", "final",
            "apply", "from", "id", "version", "ext",
        ),
        "SQL" to setOf(
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
            "create", "table", "index", "view", "drop", "alter", "add", "column", "primary", "key",
            "foreign", "references", "unique", "not", "null", "default", "join", "inner", "left",
            "right", "full", "outer", "cross", "on", "group", "by", "having", "order", "asc", "desc",
            "limit", "offset", "union", "all", "distinct", "as", "and", "or", "in", "is", "like",
            "between", "exists", "case", "when", "then", "else", "end", "count", "sum", "avg", "min",
            "max", "begin", "commit", "rollback", "transaction", "if", "true", "false", "with",
            "recursive", "returning", "conflict", "replace", "virtual", "using", "fts4", "fts5",
        ),
        "Bash" to setOf(
            "if", "then", "elif", "else", "fi", "for", "while", "until", "do", "done", "case", "esac",
            "in", "function", "select", "time", "coproc", "local", "export", "readonly", "return",
            "exit", "break", "continue", "shift", "trap", "set", "unset", "source", "eval", "exec",
            "echo", "printf", "read", "cd", "pwd", "ls", "cp", "mv", "rm", "mkdir", "grep", "sed",
            "awk", "find", "git", "curl", "python", "python3", "gradle", "adb", "true", "false",
        ),
        "Dockerfile" to setOf(
            "FROM", "RUN", "CMD", "LABEL", "EXPOSE", "ENV", "ADD", "COPY", "ENTRYPOINT", "VOLUME",
            "USER", "WORKDIR", "ARG", "ONBUILD", "STOPSIGNAL", "HEALTHCHECK", "SHELL", "AS",
        ),
    )

    private val GENERIC_KEYWORDS = setOf(
        "if", "else", "elif", "for", "while", "do", "return", "break", "continue", "switch",
        "case", "default", "try", "catch", "finally", "throw", "class", "struct", "interface",
        "enum", "function", "func", "fun", "def", "fn", "val", "var", "let", "const", "import",
        "export", "from", "package", "public", "private", "protected", "static", "async", "await",
        "true", "false", "null", "nil", "None", "True", "False", "undefined", "new", "this", "self",
    )

    private val HASH_COMMENT_LANGS = setOf("Python", "Ruby", "Bash", "YAML", "TOML", "Config", "Dockerfile", "Makefile", "CMake")

    fun normalizeLanguage(raw: String): String {
        val firstToken = raw.trim().split(WHITESPACE_SPLIT).firstOrNull().orEmpty()
        if (firstToken.isEmpty()) return ""
        val cleaned = firstToken.substringBefore('{').substringBefore(':').lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return ""
        LANGUAGE_ALIASES[cleaned]?.let { return it }
        return cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    fun normalizeTabs(code: String, spacesPerTab: Int = 2): String {
        if (!code.contains('\t')) return code
        val spaces = " ".repeat(spacesPerTab.coerceIn(1, 8))
        return code.replace("\t", spaces)
    }

    /**
     * Strict structural check for JSON objects/arrays so plain text like "[Error] failed"
     * is never treated as JSON in tool-call output boxes.
     */
    fun isLikelyJson(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 2 || trimmed.length > MAX_JSON_PRETTY_CHARS) return false
        val first = trimmed[0]
        val last = trimmed[trimmed.length - 1]
        if ((first == '{' && last != '}') || (first == '[' && last != ']')) return false
        if (first != '{' && first != '[') return false
        var nextIdx = 1
        while (nextIdx < trimmed.length && trimmed[nextIdx].isWhitespace()) nextIdx++
        if (nextIdx >= trimmed.length) return false
        val second = trimmed[nextIdx]
        val validStart = if (first == '{') {
            second == '"' || second == '}'
        } else {
            second == '"' || second == '{' || second == '[' || second == '-' ||
                second.isDigit() || second == ']' ||
                trimmed.startsWith("true", startIndex = nextIdx) ||
                trimmed.startsWith("false", startIndex = nextIdx) ||
                trimmed.startsWith("null", startIndex = nextIdx)
        }
        if (!validStart) return false
        return prettyPrintJson(trimmed) !== trimmed || trimmed == "{}" || trimmed == "[]"
    }

    /**
     * Pure-JVM JSON pretty-printer (2-space indent).
     * Returns [raw] unchanged if input is blank, >32KB, or malformed JSON.
     */
    fun prettyPrintJson(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_JSON_PRETTY_CHARS) return raw
        val first = trimmed[0]
        if (first != '{' && first != '[') return raw
        return try {
            val out = StringBuilder(trimmed.length + 64)
            var indent = 0
            var i = 0
            var inString = false
            var escaped = false
            var depth = 0
            var sawNonWs = false
            while (i < trimmed.length) {
                val c = trimmed[i]
                if (inString) {
                    out.append(c)
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    i++
                    continue
                }
                when (c) {
                    '"' -> {
                        inString = true
                        out.append(c)
                        sawNonWs = true
                    }
                    '{', '[' -> {
                        depth++
                        out.append(c)
                        // Peek past whitespace for empty container
                        var j = i + 1
                        while (j < trimmed.length && trimmed[j].isWhitespace()) j++
                        val close = if (c == '{') '}' else ']'
                        if (j < trimmed.length && trimmed[j] == close) {
                            out.append(close)
                            depth--
                            i = j + 1
                            sawNonWs = true
                            continue
                        }
                        indent++
                        out.append('\n')
                        repeat(indent) { out.append("  ") }
                        sawNonWs = true
                    }
                    '}', ']' -> {
                        if (depth <= 0) return raw
                        depth--
                        indent = (indent - 1).coerceAtLeast(0)
                        out.append('\n')
                        repeat(indent) { out.append("  ") }
                        out.append(c)
                        sawNonWs = true
                    }
                    ',' -> {
                        out.append(',')
                        out.append('\n')
                        repeat(indent) { out.append("  ") }
                    }
                    ':' -> {
                        out.append(": ")
                    }
                    ' ', '\t', '\r', '\n' -> Unit
                    else -> {
                        out.append(c)
                        sawNonWs = true
                    }
                }
                i++
            }
            if (inString || depth != 0 || !sawNonWs) raw else out.toString()
        } catch (_: Exception) {
            raw
        }
    }

    /**
     * Tokenizes [code] for [language] into non-overlapping, ordered [SyntaxSpan]s.
     * Never throws; returns empty list above [MAX_HIGHLIGHT_CHARS].
     */
    fun tokenize(code: String, language: String): List<SyntaxSpan> {
        if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return emptyList()
        return try {
            val lang = normalizeLanguage(language)
            val raw = when (lang) {
                "Diff" -> tokenizeDiff(code)
                "JSON" -> tokenizeJson(code)
                "YAML", "TOML", "Config" -> tokenizeKeyValue(code, lang)
                "HTML", "XML" -> tokenizeMarkup(code)
                "CSS" -> tokenizeCss(code)
                "SQL" -> tokenizeSql(code)
                "Bash" -> tokenizeBash(code)
                else -> tokenizeGeneral(code, lang)
            }
            sanitizeSpans(raw, code.length)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun tokenizeDiff(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        var lineStart = 0
        while (lineStart < code.length) {
            val nl = code.indexOf('\n', lineStart)
            val lineEnd = if (nl >= 0) nl else code.length
            if (lineEnd > lineStart) {
                val c0 = code[lineStart]
                val kind = when {
                    code.startsWith("@@", lineStart) -> SyntaxTokenKind.DIFF_HUNK
                    code.startsWith("+++", lineStart) || code.startsWith("---", lineStart) ||
                        code.startsWith("diff ", lineStart) || code.startsWith("index ", lineStart) -> SyntaxTokenKind.ANNOTATION
                    c0 == '+' -> SyntaxTokenKind.DIFF_ADD
                    c0 == '-' -> SyntaxTokenKind.DIFF_REMOVE
                    else -> SyntaxTokenKind.PLAIN
                }
                if (kind != SyntaxTokenKind.PLAIN) {
                    out.add(SyntaxSpan(lineStart, lineEnd, kind))
                }
            }
            lineStart = if (nl >= 0) nl + 1 else code.length
        }
        return out
    }

    private fun tokenizeJson(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                    val end = code.indexOf('\n', i + 2).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '"' -> {
                    val end = scanQuoted(code, i, '"', multiline = false)
                    var j = end
                    while (j < code.length && (code[j] == ' ' || code[j] == '\t')) j++
                    val kind = if (j < code.length && code[j] == ':') SyntaxTokenKind.TYPE else SyntaxTokenKind.STRING
                    out.add(SyntaxSpan(i, end, kind))
                    i = end
                }
                c == '-' && i + 1 < code.length && code[i + 1].isDigit() -> {
                    val end = scanNumber(code, i + 1)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isDigit() -> {
                    val end = scanNumber(code, i)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isLetter() -> {
                    val end = scanWord(code, i)
                    val word = code.substring(i, end)
                    if (word == "true" || word == "false" || word == "null") {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
                    }
                    i = end
                }
                else -> i++
            }
        }
        return out
    }

    private fun tokenizeKeyValue(code: String, lang: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        var lineStart = 0
        while (lineStart < code.length) {
            val nl = code.indexOf('\n', lineStart)
            val lineEnd = if (nl >= 0) nl else code.length
            var i = lineStart
            while (i < lineEnd && (code[i] == ' ' || code[i] == '\t')) i++
            if (i < lineEnd) {
                val c = code[i]
                when {
                    c == '#' || (lang == "Config" && c == ';') -> {
                        out.add(SyntaxSpan(i, lineEnd, SyntaxTokenKind.COMMENT))
                    }
                    c == '[' && (lang == "TOML" || lang == "Config") -> {
                        val close = code.indexOf(']', i + 1)
                        val end = if (close in (i + 1)..lineEnd) close + 1 else lineEnd
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.ANNOTATION))
                        if (end < lineEnd) tokenizeInlineValue(code, end, lineEnd, out)
                    }
                    else -> {
                        // YAML list dash "- "
                        if (lang == "YAML" && c == '-' && (i + 1 == lineEnd || code[i + 1] == ' ')) {
                            i++
                            while (i < lineEnd && code[i] == ' ') i++
                        }
                        val sepChar = if (lang == "YAML") ':' else '='
                        val keyEnd = findUnquotedSep(code, i, lineEnd, sepChar)
                        if (keyEnd > i) {
                            var kTrim = keyEnd
                            while (kTrim > i && (code[kTrim - 1] == ' ' || code[kTrim - 1] == '\t')) kTrim--
                            if (kTrim > i) out.add(SyntaxSpan(i, kTrim, SyntaxTokenKind.TYPE))
                            tokenizeInlineValue(code, keyEnd + 1, lineEnd, out)
                        } else {
                            tokenizeInlineValue(code, i, lineEnd, out)
                        }
                    }
                }
            }
            lineStart = if (nl >= 0) nl + 1 else code.length
        }
        return out
    }

    private fun findUnquotedSep(code: String, start: Int, end: Int, sep: Char): Int {
        var i = start
        var quote: Char? = null
        while (i < end) {
            val c = code[i]
            if (quote != null) {
                if (c == '\\') { i += 2; continue }
                if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    '#' -> return -1
                    sep -> {
                        if (sep == ':') {
                            if (i + 1 == end || code[i + 1] == ' ' || code[i + 1] == '\t') return i
                        } else {
                            return i
                        }
                    }
                }
            }
            i++
        }
        return -1
    }

    private fun tokenizeInlineValue(code: String, start: Int, end: Int, out: MutableList<SyntaxSpan>) {
        var i = start
        while (i < end) {
            val c = code[i]
            when {
                c == '#' && (i == start || code[i - 1].isWhitespace()) -> {
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    return
                }
                c == '"' || c == '\'' -> {
                    val strEnd = scanQuoted(code, i, c, multiline = false).coerceAtMost(end)
                    out.add(SyntaxSpan(i, strEnd, SyntaxTokenKind.STRING))
                    i = strEnd
                }
                c.isDigit() && (i == start || !code[i - 1].isLetterOrDigit()) -> {
                    val numEnd = scanNumber(code, i).coerceAtMost(end)
                    out.add(SyntaxSpan(i, numEnd, SyntaxTokenKind.NUMBER))
                    i = numEnd
                }
                c.isLetter() -> {
                    val wordEnd = scanWord(code, i).coerceAtMost(end)
                    val w = code.substring(i, wordEnd).lowercase(Locale.ROOT)
                    if (w == "true" || w == "false" || w == "null" || w == "yes" || w == "no" || w == "none") {
                        out.add(SyntaxSpan(i, wordEnd, SyntaxTokenKind.KEYWORD))
                    }
                    i = wordEnd
                }
                else -> i++
            }
        }
    }

    private fun tokenizeMarkup(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        var i = 0
        while (i < code.length) {
            when {
                code.startsWith("<!--", i) -> {
                    val end = code.indexOf("-->", i + 4).let { if (it < 0) code.length else it + 3 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                code.startsWith("<!", i) || code.startsWith("<?", i) -> {
                    val end = code.indexOf('>', i + 2).let { if (it < 0) code.length else it + 1 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.ANNOTATION))
                    i = end
                }
                code[i] == '<' && i + 1 < code.length && (code[i + 1].isLetter() || code[i + 1] == '/') -> {
                    val tagNameStart = if (code[i + 1] == '/') i + 2 else i + 1
                    var j = tagNameStart
                    while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == ':' || code[j] == '_')) j++
                    if (j > tagNameStart) {
                        out.add(SyntaxSpan(i, j, SyntaxTokenKind.KEYWORD))
                    }
                    i = j
                    // Scan attributes until '>'
                    while (i < code.length && code[i] != '>') {
                        val c = code[i]
                        when {
                            c == '"' || c == '\'' -> {
                                val strEnd = scanQuoted(code, i, c, multiline = true)
                                out.add(SyntaxSpan(i, strEnd, SyntaxTokenKind.STRING))
                                i = strEnd
                            }
                            c.isLetter() || c == ':' || c == '_' -> {
                                val aStart = i
                                while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '-' || code[i] == ':' || code[i] == '_' || code[i] == '.')) i++
                                out.add(SyntaxSpan(aStart, i, SyntaxTokenKind.TYPE))
                            }
                            c == '/' && i + 1 < code.length && code[i + 1] == '>' -> {
                                out.add(SyntaxSpan(i, i + 2, SyntaxTokenKind.KEYWORD))
                                i += 2
                                break
                            }
                            else -> i++
                        }
                    }
                    if (i < code.length && code[i] == '>') {
                        out.add(SyntaxSpan(i, i + 1, SyntaxTokenKind.KEYWORD))
                        i++
                    }
                }
                code[i] == '&' -> {
                    val semi = code.indexOf(';', i + 1)
                    if (semi in (i + 2)..(i + 12)) {
                        val inner = code.substring(i + 1, semi)
                        if (inner.all { it.isLetterOrDigit() || it == '#' }) {
                            out.add(SyntaxSpan(i, semi + 1, SyntaxTokenKind.ANNOTATION))
                            i = semi + 1
                            continue
                        }
                    }
                    i++
                }
                else -> i++
            }
        }
        return out
    }

    private fun tokenizeCss(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '"' || c == '\'' -> {
                    val end = scanQuoted(code, i, c, multiline = false)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c == '@' -> {
                    val end = scanWord(code, i + 1)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
                    i = end
                }
                c == '#' && i + 1 < code.length && code[i + 1].isLetterOrDigit() -> {
                    var j = i + 1
                    while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_')) j++
                    val hexPart = code.substring(i + 1, j)
                    val kind = if (hexPart.length in setOf(3, 4, 6, 8) && hexPart.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                        SyntaxTokenKind.NUMBER
                    } else {
                        SyntaxTokenKind.TYPE
                    }
                    out.add(SyntaxSpan(i, j, kind))
                    i = j
                }
                c.isDigit() -> {
                    var end = scanNumber(code, i)
                    while (end < code.length && (code[end].isLetter() || code[end] == '%')) end++
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isLetter() || c == '-' -> {
                    val aStart = i
                    while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '-' || code[i] == '_')) i++
                    var j = i
                    while (j < code.length && code[j] == ' ') j++
                    if (j < code.length && code[j] == ':' && (j + 1 >= code.length || code[j + 1] != ':')) {
                        out.add(SyntaxSpan(aStart, i, SyntaxTokenKind.TYPE))
                    } else if (j < code.length && code[j] == '(') {
                        out.add(SyntaxSpan(aStart, i, SyntaxTokenKind.FUNCTION))
                    }
                }
                else -> i++
            }
        }
        return out
    }

    private fun tokenizeSql(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        val keywords = KEYWORDS_BY_LANG["SQL"] ?: emptySet()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '-' && i + 1 < code.length && code[i + 1] == '-' -> {
                    val end = code.indexOf('\n', i + 2).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '\'' || c == '"' -> {
                    val end = scanQuoted(code, i, c, multiline = true)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c.isDigit() -> {
                    val end = scanNumber(code, i)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isLetter() || c == '_' -> {
                    val end = scanWord(code, i)
                    val word = code.substring(i, end)
                    if (keywords.contains(word.lowercase(Locale.ROOT))) {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
                    } else if (lookaheadParen(code, end)) {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.FUNCTION))
                    }
                    i = end
                }
                else -> i++
            }
        }
        return out
    }

    private fun tokenizeBash(code: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        val keywords = KEYWORDS_BY_LANG["Bash"] ?: emptySet()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '#' && (i == 0 || code[i - 1].isWhitespace() || code[i - 1] == ';') -> {
                    val end = code.indexOf('\n', i + 1).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                c == '\'' -> {
                    val end = code.indexOf('\'', i + 1).let { if (it < 0) code.length else it + 1 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c == '"' -> {
                    val end = scanQuoted(code, i, '"', multiline = true)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c == '$' -> {
                    val end = when {
                        i + 1 < code.length && code[i + 1] == '{' -> {
                            code.indexOf('}', i + 2).let { if (it < 0) code.length else it + 1 }
                        }
                        i + 1 < code.length && (code[i + 1].isLetterOrDigit() || code[i + 1] == '_' || code[i + 1] == '?' || code[i + 1] == '@') -> {
                            if (code[i + 1] == '?' || code[i + 1] == '@') i + 2 else scanWord(code, i + 1)
                        }
                        else -> i + 1
                    }
                    if (end > i + 1) {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
                        i = end
                    } else {
                        i++
                    }
                }
                c == '-' && i + 1 < code.length && (code[i + 1] == '-' || code[i + 1].isLetter()) &&
                    (i == 0 || code[i - 1].isWhitespace()) -> {
                    var j = i + 1
                    while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_')) j++
                    out.add(SyntaxSpan(i, j, SyntaxTokenKind.ANNOTATION))
                    i = j
                }
                c.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit()) -> {
                    val end = scanNumber(code, i)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isLetter() || c == '_' -> {
                    val end = scanWord(code, i)
                    val word = code.substring(i, end)
                    var j = end
                    if (j < code.length && code[j] == '=') {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
                    } else if (keywords.contains(word)) {
                        out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
                    }
                    i = end
                }
                else -> i++
            }
        }
        return out
    }

    private fun tokenizeGeneral(code: String, lang: String): List<SyntaxSpan> {
        val out = mutableListOf<SyntaxSpan>()
        val keywords = KEYWORDS_BY_LANG[lang]
            ?: if (lang == "JSX") KEYWORDS_BY_LANG["JavaScript"]
            else if (lang == "TSX") KEYWORDS_BY_LANG["TypeScript"]
            else GENERIC_KEYWORDS
        val effectiveKeywords = keywords ?: GENERIC_KEYWORDS
        val useHashComment = lang in HASH_COMMENT_LANGS
        val useSlashComment = lang !in setOf("Python", "Ruby")
        val useTripleQuote = lang == "Python" || lang == "Kotlin" || lang == "Dart"

        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                useSlashComment && c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                    val end = code.indexOf('\n', i + 2).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                useSlashComment && c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                lang == "Lua" && c == '-' && i + 1 < code.length && code[i + 1] == '-' -> {
                    val end = code.indexOf('\n', i + 2).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                useHashComment && c == '#' -> {
                    val end = code.indexOf('\n', i + 1).let { if (it < 0) code.length else it }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                    i = end
                }
                (lang == "C" || lang == "C++" || lang == "C#") && c == '#' &&
                    (i == 0 || code[i - 1] == '\n' || isLineIndentOnly(code, i)) -> {
                    var j = i + 1
                    while (j < code.length && (code[j].isLetter() || code[j] == '_')) j++
                    out.add(SyntaxSpan(i, j, SyntaxTokenKind.ANNOTATION))
                    i = j
                }
                useTripleQuote && (code.startsWith("\"\"\"", i) || (lang == "Python" && code.startsWith("'''", i))) -> {
                    val delim = code.substring(i, i + 3)
                    val end = code.indexOf(delim, i + 3).let { if (it < 0) code.length else it + 3 }
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c == '"' || c == '\'' || c == '`' -> {
                    val multiline = c == '`'
                    val end = scanQuoted(code, i, c, multiline = multiline)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
                    i = end
                }
                c == '@' && i + 1 < code.length && (code[i + 1].isLetter() || code[i + 1] == '_') -> {
                    val end = scanWord(code, i + 1)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.ANNOTATION))
                    i = end
                }
                c.isDigit() -> {
                    val end = scanNumber(code, i)
                    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
                    i = end
                }
                c.isLetter() || c == '_' -> {
                    val end = scanWord(code, i)
                    val word = code.substring(i, end)
                    val kind = when {
                        effectiveKeywords.contains(word) -> SyntaxTokenKind.KEYWORD
                        lang == "Rust" && end < code.length && code[end] == '!' -> SyntaxTokenKind.FUNCTION
                        lookaheadParen(code, end) -> SyntaxTokenKind.FUNCTION
                        word in COMMON_TYPES -> SyntaxTokenKind.TYPE
                        word.length >= 2 && word[0].isUpperCase() && word.any { it.isLowerCase() } -> SyntaxTokenKind.TYPE
                        word.length >= 3 && word.all { it.isUpperCase() || it.isDigit() || it == '_' } -> SyntaxTokenKind.ANNOTATION
                        else -> SyntaxTokenKind.PLAIN
                    }
                    if (kind != SyntaxTokenKind.PLAIN) {
                        val spanEnd = if (lang == "Rust" && kind == SyntaxTokenKind.FUNCTION && end < code.length && code[end] == '!') end + 1 else end
                        out.add(SyntaxSpan(i, spanEnd, kind))
                        i = spanEnd
                    } else {
                        i = end
                    }
                }
                else -> i++
            }
        }
        return out
    }

    private fun isLineIndentOnly(code: String, pos: Int): Boolean {
        var k = pos - 1
        while (k >= 0 && code[k] != '\n') {
            if (code[k] != ' ' && code[k] != '\t') return false
            k--
        }
        return true
    }

    private fun scanQuoted(code: String, start: Int, quote: Char, multiline: Boolean): Int {
        var i = start + 1
        while (i < code.length) {
            val c = code[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) return i + 1
            if (!multiline && c == '\n') return i
            i++
        }
        return code.length
    }

    private fun scanNumber(code: String, start: Int): Int {
        var i = start
        if (code[i] == '0' && i + 1 < code.length) {
            val n = code[i + 1]
            if (n == 'x' || n == 'X' || n == 'b' || n == 'B' || n == 'o' || n == 'O') {
                i += 2
                while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                return i
            }
        }
        var seenDot = false
        var seenExp = false
        while (i < code.length) {
            val c = code[i]
            when {
                c.isDigit() || c == '_' -> i++
                c == '.' && !seenDot && !seenExp && i + 1 < code.length && code[i + 1].isDigit() -> {
                    seenDot = true
                    i++
                }
                (c == 'e' || c == 'E') && !seenExp -> {
                    seenExp = true
                    i++
                    if (i < code.length && (code[i] == '+' || code[i] == '-')) i++
                }
                (c == 'f' || c == 'F' || c == 'L' || c == 'l' || c == 'u' || c == 'U' || c == 'd' || c == 'D') -> {
                    i++
                    break
                }
                else -> break
            }
        }
        return i
    }

    private fun scanWord(code: String, start: Int): Int {
        var i = start
        while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
        return i
    }

    private fun lookaheadParen(code: String, pos: Int): Boolean {
        var i = pos
        while (i < code.length && (code[i] == ' ' || code[i] == '\t')) i++
        return i < code.length && code[i] == '('
    }

    private fun sanitizeSpans(spans: List<SyntaxSpan>, length: Int): List<SyntaxSpan> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedWith(compareBy({ it.start }, { it.end }))
        val out = ArrayList<SyntaxSpan>(sorted.size)
        var cursor = 0
        for (span in sorted) {
            val s = span.start.coerceIn(0, length)
            val e = span.end.coerceIn(0, length)
            if (e <= s || s < cursor) continue
            out.add(SyntaxSpan(s, e, span.kind))
            cursor = e
        }
        return out
    }

    private val WHITESPACE_SPLIT = Regex("""\s+""")
}
