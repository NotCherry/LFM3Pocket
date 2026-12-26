package com.notcherry.lfm3pocket

import org.junit.Assert.*
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun boldItalicAndLink() {
        val blocks = MarkdownParser.parse("Say **hello** and *world* plus [docs](https://example.com/a).")
        assertEquals(1, blocks.size)
        val para = blocks[0] as MdBlock.Paragraph
        val plain = MarkdownParser.inlinesPlain(para.inlines)
        assertEquals("Say hello and world plus docs.", plain)
        assertTrue(para.inlines.any { it is MdInline.Bold })
        assertTrue(para.inlines.any { it is MdInline.Italic })
        val link = para.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("docs", link.text)
        assertEquals("https://example.com/a", link.url)
    }

    @Test
    fun headingsListsAndFencedCode() {
        val md = """
            # Title
            ## Sub
            - one
            - two
            1. first
            2. second
            ```kotlin
            val x = 1
            ```
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        assertTrue(blocks[0] is MdBlock.Heading && (blocks[0] as MdBlock.Heading).level == 1)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 2 })
        val bullets = blocks.filterIsInstance<MdBlock.BulletList>().single()
        assertEquals(2, bullets.items.size)
        val ordered = blocks.filterIsInstance<MdBlock.OrderedList>().single()
        assertEquals(2, ordered.items.size)
        val code = blocks.filterIsInstance<MdBlock.CodeFence>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1", code.code)
        assertTrue(code.closed)
    }

    @Test
    fun parseFailureFallsBackToPlainParagraph() {
        val blocks = MarkdownParser.parse("**not closed and [broken](link")
        assertFalse(blocks.isEmpty())
        assertNotNull(MarkdownParser.plainText(blocks))
    }

    @Test
    fun snakeCaseDoesNotTriggerItalic() {
        val blocks = MarkdownParser.parse("Call fs_write_file with my_variable_name now.")
        val para = blocks.single() as MdBlock.Paragraph
        assertFalse("snake_case must not parse as italic", para.inlines.any { it is MdInline.Italic })
        assertEquals("Call fs_write_file with my_variable_name now.", MarkdownParser.inlinesPlain(para.inlines))
    }

    @Test
    fun emphasisDoesNotEatInlineCode() {
        val blocks = MarkdownParser.parse("Compute 2 * 3 and `4 * 5` cleanly.")
        val para = blocks.single() as MdBlock.Paragraph
        val code = para.inlines.filterIsInstance<MdInline.Code>().single()
        assertEquals("4 * 5", code.value)
        assertFalse(para.inlines.any { it is MdInline.Italic })
    }

    @Test
    fun multiBacktickCodeAndEscapes() {
        val blocks = MarkdownParser.parse("Use ``a `b` c`` and \\*literal\\* stars.")
        val para = blocks.single() as MdBlock.Paragraph
        val code = para.inlines.filterIsInstance<MdInline.Code>().single()
        assertEquals("a `b` c", code.value)
        assertFalse(para.inlines.any { it is MdInline.Italic })
        assertTrue(MarkdownParser.inlinesPlain(para.inlines).contains("*literal*"))
    }

    @Test
    fun balancedParensInLinkAndFormattedLabel() {
        val md = "See [**Kotlin** docs](https://en.wikipedia.org/wiki/Kotlin_(programming_language))."
        val para = MarkdownParser.parse(md).single() as MdBlock.Paragraph
        val link = para.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://en.wikipedia.org/wiki/Kotlin_(programming_language)", link.url)
        assertTrue(link.labelInlines.any { it is MdInline.Bold })
        assertEquals("Kotlin docs", link.text)
    }

    @Test
    fun urlSanitizerRejectsUnsafeSchemes() {
        assertEquals("https://example.com", MarkdownParser.sanitizeUrl(" https://example.com "))
        assertEquals("http://localhost:8080/a", MarkdownParser.sanitizeUrl("http://localhost:8080/a"))
        assertEquals("mailto:a@b.com", MarkdownParser.sanitizeUrl("mailto:a@b.com"))
        assertEquals("tel:+48123456789", MarkdownParser.sanitizeUrl("tel:+48123456789"))
        assertNull(MarkdownParser.sanitizeUrl("javascript:alert(1)"))
        assertNull(MarkdownParser.sanitizeUrl("file:///etc/passwd"))
        assertNull(MarkdownParser.sanitizeUrl("data:text/html,hi"))
        assertNull(MarkdownParser.sanitizeUrl("https://evil.com/\nfoo"))
    }

    @Test
    fun bareAutolinkTrimsTrailingPunctuation() {
        val para = MarkdownParser.parse("Visit https://example.com/path_(1).").single() as MdBlock.Paragraph
        val link = para.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://example.com/path_(1)", link.url)
    }

    @Test
    fun codeFencesHandleLeadingBlankLinesTildesAndFourBackticks() {
        val md = """
            ````markdown
            
            ```kt
            val a = 1
            ```
            ````
            ~~~bash
            echo hi
            ~~~
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        assertEquals(2, blocks.size)
        val nested = blocks[0] as MdBlock.CodeFence
        assertEquals("markdown", nested.language)
        assertTrue("Leading blank line must be preserved", nested.code.startsWith("\n```kt"))
        val tilde = blocks[1] as MdBlock.CodeFence
        assertEquals("bash", tilde.language)
        assertEquals("echo hi", tilde.code)
    }

    @Test
    fun gfmTableAlignmentsEscapedPipesAndInlineCodePipes() {
        val md = """
            | Left | Center | Right |
            | :--- | :---: | ---: |
            | `a | b` | x \| y | **42** |
            | short | row |
        """.trimIndent()
        val table = MarkdownParser.parse(md).single() as MdBlock.Table
        assertEquals(listOf(TableAlign.LEFT, TableAlign.CENTER, TableAlign.RIGHT), table.alignments)
        assertEquals(3, table.headers.size)
        assertEquals(2, table.rows.size)
        assertEquals("a | b", MarkdownParser.inlinesPlain(table.rows[0][0]))
        assertEquals("x | y", MarkdownParser.inlinesPlain(table.rows[0][1]))
        assertTrue(table.rows[0][2].any { it is MdInline.Bold })
        assertEquals("", MarkdownParser.inlinesPlain(table.rows[1][2]))
    }

    @Test
    fun nestedListsOrderedStartAndTaskCheckboxes() {
        val md = """
            - [x] Done task
            - [ ] Open task
              - Nested bullet
            3. Third
            4. Fourth
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        val bullets = blocks[0] as MdBlock.BulletList
        assertEquals(2, bullets.items.size)
        assertEquals(true, bullets.items[0].checked)
        assertEquals(false, bullets.items[1].checked)
        assertTrue(bullets.items[1].blocks.any { it is MdBlock.BulletList })
        val ordered = blocks[1] as MdBlock.OrderedList
        assertEquals(3, ordered.start)
        assertEquals(2, ordered.items.size)
    }

    @Test
    fun blockQuotesAndAllCalloutKinds() {
        val md = """
            > [!NOTE]
            > A note body

            > [!TIP] Quick tip
            > Helpful hint

            > [!IMPORTANT]
            > Read this

            > [!WARNING]
            > Careful

            > [!CAUTION]
            > Danger

            > Plain quote
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        val callouts = blocks.filterIsInstance<MdBlock.Callout>()
        assertEquals(
            listOf(CalloutKind.NOTE, CalloutKind.TIP, CalloutKind.IMPORTANT, CalloutKind.WARNING, CalloutKind.CAUTION),
            callouts.map { it.kind },
        )
        assertEquals("Quick tip", callouts[1].title)
        assertTrue(blocks.any { it is MdBlock.BlockQuote })
    }

    @Test
    fun mathBlocksAndCurrencySafeInlineMath() {
        val md = """
            The price is ${'$'}5 and ${'$'}10 today.

            Inline formula: ${'$'}x^2 + y^2 = r^2${'$'} and \(\alpha + \beta\).

            $$
            \frac{a}{b} = c
            $$
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        val pricePara = blocks[0] as MdBlock.Paragraph
        assertFalse("Currency must not parse as math", pricePara.inlines.any { it is MdInline.Math })
        val inlinePara = blocks[1] as MdBlock.Paragraph
        assertEquals(2, inlinePara.inlines.filterIsInstance<MdInline.Math>().size)
        val mathBlock = blocks[2] as MdBlock.MathBlock
        assertTrue(mathBlock.closed)
        assertEquals("\\frac{a}{b} = c", mathBlock.latex)
    }

    @Test
    fun detailsHtmlInlineEntitiesAndFootnotes() {
        val md = """
            Title
            =====

            ---

            Press <kbd>Ctrl</kbd> + <kbd>C</kbd>, H<sub>2</sub>O, x<sup>2</sup>, <mark>hi</mark>, ~~old~~ &amp; &mdash;[^1]

            <details>
            <summary>More info</summary>
            Hidden **content**
            </details>

            [^1]: Footnote body
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        assertTrue(blocks[0] is MdBlock.Heading && (blocks[0] as MdBlock.Heading).level == 1)
        assertTrue(blocks.any { it is MdBlock.HorizontalRule })
        val para = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertTrue(para.inlines.any { it is MdInline.Kbd })
        assertTrue(para.inlines.any { it is MdInline.Subscript })
        assertTrue(para.inlines.any { it is MdInline.Superscript })
        assertTrue(para.inlines.any { it is MdInline.Highlight })
        assertTrue(para.inlines.any { it is MdInline.Strikethrough })
        assertTrue(para.inlines.any { it is MdInline.FootnoteRef && it.id == "1" })
        val plain = MarkdownParser.inlinesPlain(para.inlines)
        assertTrue(plain.contains("& —"))
        val details = blocks.filterIsInstance<MdBlock.Details>().single()
        assertEquals("More info", MarkdownParser.inlinesPlain(details.summary))
        val footnotes = blocks.filterIsInstance<MdBlock.Footnotes>().single()
        assertEquals("1", footnotes.definitions.single().id)
    }

    @Test
    fun streamingModeToleratesUnclosedTailTokens() {
        val md = "Intro **streaming bold\n\n```kt\nval x = 1"
        val blocks = MarkdownParser.parse(md, streaming = true)
        val para = blocks[0] as MdBlock.Paragraph
        assertTrue(para.inlines.any { it is MdInline.Bold })
        val fence = blocks[1] as MdBlock.CodeFence
        assertFalse(fence.closed)
        assertEquals("kt", fence.language)
    }

    @Test
    fun singleLineDetailsAndSetextPipeAndCurrencyBeforeMath() {
        val singleDetails = MarkdownParser.parse("<details><summary>A</summary>B</details>")
        val details = singleDetails.single() as MdBlock.Details
        assertEquals("A", MarkdownParser.inlinesPlain(details.summary))
        assertEquals("B", MarkdownParser.plainText(details.blocks))

        val setextPipe = MarkdownParser.parse("Foo | Bar\n---")
        val heading = setextPipe.single() as MdBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("Foo | Bar", MarkdownParser.inlinesPlain(heading.inlines))

        val mixed = MarkdownParser.parse("Pay ${'$'}5 where ${'$'}x = 1${'$'}")
        val para = mixed.single() as MdBlock.Paragraph
        val mathNodes = para.inlines.filterIsInstance<MdInline.Math>()
        assertEquals(1, mathNodes.size)
        assertEquals("x = 1", mathNodes[0].latex)
        assertTrue(MarkdownParser.inlinesPlain(para.inlines).contains("${'$'}5"))
    }
}
