package com.notcherry.lfm3pocket

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class CodeSyntaxHighlighterTest {
    @Test
    fun normalizesCommonAliases() {
        assertEquals("Kotlin", CodeSyntaxHighlighter.normalizeLanguage("kt"))
        assertEquals("Kotlin", CodeSyntaxHighlighter.normalizeLanguage("kotlin title=\"Main.kt\""))
        assertEquals("Python", CodeSyntaxHighlighter.normalizeLanguage("py3"))
        assertEquals("Bash", CodeSyntaxHighlighter.normalizeLanguage("shell"))
        assertEquals("C++", CodeSyntaxHighlighter.normalizeLanguage("cpp"))
        assertEquals("TypeScript", CodeSyntaxHighlighter.normalizeLanguage("ts"))
        assertEquals("JSON", CodeSyntaxHighlighter.normalizeLanguage("jsonc"))
        assertEquals("Diff", CodeSyntaxHighlighter.normalizeLanguage("patch"))
        assertEquals("", CodeSyntaxHighlighter.normalizeLanguage("plaintext"))
    }

    @Test
    fun tokenizesKotlinAndChecksKinds() {
        val code = """
            // greeting
            @Composable
            fun hello(name: String): Int {
                val msg = "hi"
                return 42
            }
        """.trimIndent()
        val spans = CodeSyntaxHighlighter.tokenize(code, "kt")
        assertValidNonOverlapping(spans, code.length)
        assertHasToken(code, spans, "// greeting", SyntaxTokenKind.COMMENT)
        assertHasToken(code, spans, "@Composable", SyntaxTokenKind.ANNOTATION)
        assertHasToken(code, spans, "fun", SyntaxTokenKind.KEYWORD)
        assertHasToken(code, spans, "hello", SyntaxTokenKind.FUNCTION)
        assertHasToken(code, spans, "String", SyntaxTokenKind.TYPE)
        assertHasToken(code, spans, "\"hi\"", SyntaxTokenKind.STRING)
        assertHasToken(code, spans, "42", SyntaxTokenKind.NUMBER)
    }

    @Test
    fun tokenizesJsonYamlSqlHtmlBashDiff() {
        val json = """{"name": "Hanami", "ok": true, "n": -3.5}"""
        val jsonSpans = CodeSyntaxHighlighter.tokenize(json, "json")
        assertValidNonOverlapping(jsonSpans, json.length)
        assertHasToken(json, jsonSpans, "\"name\"", SyntaxTokenKind.TYPE)
        assertHasToken(json, jsonSpans, "\"Hanami\"", SyntaxTokenKind.STRING)
        assertHasToken(json, jsonSpans, "true", SyntaxTokenKind.KEYWORD)
        assertHasToken(json, jsonSpans, "-3.5", SyntaxTokenKind.NUMBER)

        val sql = "SELECT id FROM notes WHERE title = 'test' -- note"
        val sqlSpans = CodeSyntaxHighlighter.tokenize(sql, "sql")
        assertValidNonOverlapping(sqlSpans, sql.length)
        assertHasToken(sql, sqlSpans, "SELECT", SyntaxTokenKind.KEYWORD)
        assertHasToken(sql, sqlSpans, "'test'", SyntaxTokenKind.STRING)
        assertHasToken(sql, sqlSpans, "-- note", SyntaxTokenKind.COMMENT)

        val diff = "@@ -1,2 +1,2 @@\n-old\n+new"
        val diffSpans = CodeSyntaxHighlighter.tokenize(diff, "diff")
        assertValidNonOverlapping(diffSpans, diff.length)
        assertHasToken(diff, diffSpans, "@@ -1,2 +1,2 @@", SyntaxTokenKind.DIFF_HUNK)
        assertHasToken(diff, diffSpans, "-old", SyntaxTokenKind.DIFF_REMOVE)
        assertHasToken(diff, diffSpans, "+new", SyntaxTokenKind.DIFF_ADD)

        val html = "<div class=\"box\">a &amp; b</div>"
        val htmlSpans = CodeSyntaxHighlighter.tokenize(html, "html")
        assertValidNonOverlapping(htmlSpans, html.length)
        assertHasToken(html, htmlSpans, "<div", SyntaxTokenKind.KEYWORD)
        assertHasToken(html, htmlSpans, "class", SyntaxTokenKind.TYPE)
        assertHasToken(html, htmlSpans, "\"box\"", SyntaxTokenKind.STRING)
        assertHasToken(html, htmlSpans, "&amp;", SyntaxTokenKind.ANNOTATION)

        val bash = "export FOO=\"bar\" # comment\necho \$FOO --flag"
        val bashSpans = CodeSyntaxHighlighter.tokenize(bash, "bash")
        assertValidNonOverlapping(bashSpans, bash.length)
        assertHasToken(bash, bashSpans, "export", SyntaxTokenKind.KEYWORD)
        assertHasToken(bash, bashSpans, "\"bar\"", SyntaxTokenKind.STRING)
        assertHasToken(bash, bashSpans, "# comment", SyntaxTokenKind.COMMENT)
        assertHasToken(bash, bashSpans, "\$FOO", SyntaxTokenKind.TYPE)
        assertHasToken(bash, bashSpans, "--flag", SyntaxTokenKind.ANNOTATION)
    }

    @Test
    fun prettyPrintsValidJsonAndPreservesInvalid() {
        val compact = """{"a":1,"b":[true,{"c":"x:y"}]}"""
        val pretty = CodeSyntaxHighlighter.prettyPrintJson(compact)
        assertTrue(pretty.contains("\n  \"a\": 1,"))
        assertTrue(pretty.contains("\"c\": \"x:y\""))
        assertEquals("not json", CodeSyntaxHighlighter.prettyPrintJson("not json"))
        assertEquals("{unclosed", CodeSyntaxHighlighter.prettyPrintJson("{unclosed"))
        assertTrue(CodeSyntaxHighlighter.isLikelyJson(compact))
        assertTrue(CodeSyntaxHighlighter.isLikelyJson("[1, 2]"))
        assertTrue(CodeSyntaxHighlighter.isLikelyJson("{}"))
        assertFalse(CodeSyntaxHighlighter.isLikelyJson("[Error] failed"))
        assertFalse(CodeSyntaxHighlighter.isLikelyJson("[note] text"))
        assertFalse(CodeSyntaxHighlighter.isLikelyJson("plain"))
    }

    @Test
    fun normalizeTabsReplacesWithTwoSpaces() {
        assertEquals("  val x = 1", CodeSyntaxHighlighter.normalizeTabs("\tval x = 1", 2))
    }

    @Test
    fun tokenizerProducesValidSpansOnRandomInput() {
        val langs = listOf("kotlin", "python", "json", "yaml", "html", "css", "sql", "bash", "diff", "")
        val rng = Random(42L)
        val chars = "abcABC0123_@#\"'`/<>-+:=;(){}[]., \t\n!$&\\"
        repeat(80) {
            val len = rng.nextInt(300)
            val code = buildString(len) { repeat(len) { append(chars[rng.nextInt(chars.length)]) } }
            val spans = CodeSyntaxHighlighter.tokenize(code, langs[rng.nextInt(langs.size)])
            assertValidNonOverlapping(spans, code.length)
        }
    }

    private fun assertValidNonOverlapping(spans: List<SyntaxSpan>, length: Int) {
        var prevEnd = 0
        for (span in spans) {
            assertTrue("span start < 0: $span", span.start >= 0)
            assertTrue("span end > length: $span (len=$length)", span.end <= length)
            assertTrue("span empty/inverted: $span", span.end > span.start)
            assertTrue("spans overlap or out of order: prevEnd=$prevEnd span=$span", span.start >= prevEnd)
            prevEnd = span.end
        }
    }

    private fun assertHasToken(code: String, spans: List<SyntaxSpan>, needle: String, expected: SyntaxTokenKind) {
        val hit = spans.any { code.substring(it.start, it.end) == needle && it.kind == expected }
        assertTrue("Expected token '$needle' with kind $expected in $spans", hit)
    }
}
