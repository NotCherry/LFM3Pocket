@file:Suppress("MaxLineLength") // Compact markdown test fixtures.

package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        val md =
            """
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
    fun indentedCodeFencesAndInsideLists() {
        val md =
            """
            1. First step
               ```kotlin
               fun greet() {
                   println("hi")
               }
               ```
            2. Second step
            """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        val ordered = blocks.filterIsInstance<MdBlock.OrderedList>().single()
        assertEquals(1, ordered.startNumber)
        assertEquals(2, ordered.items.size)
        val code =
            ordered.items[0]
                .blocks
                .filterIsInstance<MdBlock.CodeFence>()
                .single()
        assertEquals("kotlin", code.language)
        assertEquals("fun greet() {\n    println(\"hi\")\n}", code.code)
        assertTrue(MarkdownParser.plainText(ordered.items[1].blocks).contains("Second step"))
    }

    @Test
    fun indentedFenceWithZeroToThreeSpacesAndFourSpacesNotFence() {
        for (spaces in 0..3) {
            val pad = " ".repeat(spaces)
            val md = "$pad```py\n${pad}x = 1\n$pad  y = 2\n$pad```"
            val code = MarkdownParser.parse(md).filterIsInstance<MdBlock.CodeFence>().single()
            assertEquals("py", code.language)
            assertEquals("x = 1\n  y = 2", code.code)
        }
        val fourSpaces = "    ```py\n    x = 1\n    ```"
        assertTrue(MarkdownParser.parse(fourSpaces).none { it is MdBlock.CodeFence })
    }

    @Test
    fun streamingPartialFenceOpenersDoNotEmitEmptyInlineCode() {
        val cases =
            listOf(
                "`",
                "``",
                "``py",
                "  ``",
                "   ``kotlin",
                "Here is the code:\n``",
                "Here is the code:\n``py",
                "Empty inline `` stays text",
            )
        for (src in cases) {
            val allInlines = collectInlines(MarkdownParser.parse(src))
            assertTrue(
                "Unexpected empty MdInline.Code for input: $src -> $allInlines",
                allInlines.none { it is MdInline.Code && it.value.isEmpty() },
            )
        }
        val split = MarkdownParser.parse("Here is the code:\n``py")
        assertEquals(2, split.size)
        assertEquals("Here is the code:", MarkdownParser.plainText(listOf(split[0])))
        assertEquals("``py", MarkdownParser.plainText(listOf(split[1])))
    }

    @Test
    fun asciiBoxTablesAndGfmTablesWorkWhileProseSoftWraps() {
        val pipeTable =
            """
            | Name | Score |
            | --- | --- |
            | Ada | 10 |
            """.trimIndent()
        val parsedPipe = MarkdownParser.parse(pipeTable).single() as MdBlock.Table
        assertEquals(listOf("Name", "Score"), parsedPipe.headers.map(MarkdownParser::inlinesPlain))
        assertEquals(listOf("Ada", "10"), parsedPipe.rows.single().map(MarkdownParser::inlinesPlain))

        val boxTable =
            """
            +------+-------+
            | Ada  | 10    |
            +------+-------+
            """.trimIndent()
        assertEquals(boxTable, MarkdownParser.plainText(MarkdownParser.parse(boxTable)))

        val proseBlocks = MarkdownParser.parse("This is a soft wrapped\nparagraph line.")
        assertEquals("This is a soft wrapped paragraph line.", MarkdownParser.plainText(proseBlocks))
    }

    @Test
    fun unclosedStreamingMarkersDoNotHangOrThrow() {
        val unclosed = "[link](url".repeat(500) + "**" + "*".repeat(500) + "`".repeat(3)
        assertFalse(MarkdownParser.parse(unclosed).isEmpty())
    }

    @Test
    fun snakeCaseDoesNotTriggerItalic() {
        val para = MarkdownParser.parse("Call fs_write_file with my_variable_name now.").single() as MdBlock.Paragraph
        assertFalse(para.inlines.any { it is MdInline.Italic })
        assertEquals("Call fs_write_file with my_variable_name now.", MarkdownParser.inlinesPlain(para.inlines))
    }

    @Test
    fun emphasisDoesNotEatInlineCode() {
        val para = MarkdownParser.parse("Compute 2 * 3 and `4 * 5` cleanly.").single() as MdBlock.Paragraph
        assertEquals(
            "4 * 5",
            para.inlines
                .filterIsInstance<MdInline.Code>()
                .single()
                .value,
        )
        assertFalse(para.inlines.any { it is MdInline.Italic })
    }

    @Test
    fun multiBacktickCodeAndEscapes() {
        val para = MarkdownParser.parse("Use ``a `b` c`` and \\*literal\\* stars.").single() as MdBlock.Paragraph
        assertEquals(
            "a `b` c",
            para.inlines
                .filterIsInstance<MdInline.Code>()
                .single()
                .value,
        )
        assertFalse(para.inlines.any { it is MdInline.Italic })
        assertTrue(MarkdownParser.inlinesPlain(para.inlines).contains("*literal*"))
    }

    @Test
    fun balancedParensInLinkAndSanitizerAndAutolink() {
        val md = "See [**Kotlin** docs](https://en.wikipedia.org/wiki/Kotlin_(programming_language))."
        val link = (MarkdownParser.parse(md).single() as MdBlock.Paragraph).inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://en.wikipedia.org/wiki/Kotlin_(programming_language)", link.url)
        assertTrue(link.labelInlines.any { it is MdInline.Bold })
        assertEquals("Kotlin docs", link.text)
        assertNull(MarkdownParser.sanitizeUrl("javascript:alert(1)"))
        assertNull(MarkdownParser.sanitizeUrl("file:///etc/passwd"))
        val bare =
            (
                MarkdownParser
                    .parse(
                        "Visit https://example.com/path_(1).",
                    ).single() as MdBlock.Paragraph
            ).inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://example.com/path_(1)", bare.url)
    }

    @Test
    fun codeFencesHandleLeadingBlankLinesTildesAndFourBackticks() {
        val md = "````markdown\n\n```kt\nval a = 1\n```\n````\n~~~bash\necho hi\n~~~"
        val blocks = MarkdownParser.parse(md)
        assertEquals(2, blocks.size)
        assertTrue((blocks[0] as MdBlock.CodeFence).code.startsWith("\n```kt"))
        assertEquals("bash", (blocks[1] as MdBlock.CodeFence).language)
    }

    @Test
    fun gfmTableAlignmentsEscapedPipesAndInlineCodePipes() {
        val md =
            """
            | Left | Center | Right |
            | :--- | :---: | ---: |
            | `a | b` | x \| y | **42** |
            | short | row |
            """.trimIndent()
        val table = MarkdownParser.parse(md).single() as MdBlock.Table
        assertEquals(listOf(TableAlign.LEFT, TableAlign.CENTER, TableAlign.RIGHT), table.alignments)
        assertEquals("a | b", MarkdownParser.inlinesPlain(table.rows[0][0]))
        assertEquals("x | y", MarkdownParser.inlinesPlain(table.rows[0][1]))
        assertTrue(table.rows[0][2].any { it is MdInline.Bold })
        assertEquals("", MarkdownParser.inlinesPlain(table.rows[1][2]))
    }

    @Test
    fun nestedListsOrderedStartAndTaskCheckboxes() {
        val md = "- [x] Done task\n- [ ] Open task\n  - Nested bullet\n3. Third\n4. Fourth"
        val blocks = MarkdownParser.parse(md)
        val bullets = blocks[0] as MdBlock.BulletList
        assertEquals(true, bullets.items[0].checked)
        assertEquals(false, bullets.items[1].checked)
        assertTrue(bullets.items[1].blocks.any { it is MdBlock.BulletList })
        val ordered = blocks[1] as MdBlock.OrderedList
        assertEquals(3, ordered.startNumber)
        assertEquals(2, ordered.items.size)
    }

    @Test
    fun blockQuotesCalloutsMathDetailsAndEdgeCases() {
        val callouts =
            MarkdownParser.parse(
                "> [!NOTE]\n> A\n\n> [!TIP] T\n> B\n\n> [!IMPORTANT]\n> C\n\n> [!WARNING]\n> D\n\n> [!CAUTION]\n> E\n\n> Quote",
            )
        assertEquals(
            listOf(CalloutKind.NOTE, CalloutKind.TIP, CalloutKind.IMPORTANT, CalloutKind.WARNING, CalloutKind.CAUTION),
            callouts.filterIsInstance<MdBlock.Callout>().map { it.kind },
        )
        assertTrue(callouts.any { it is MdBlock.BlockQuote })

        val mixedMath = MarkdownParser.parse("Pay ${'$'}5 where ${'$'}x = 1${'$'}").single() as MdBlock.Paragraph
        assertEquals(
            "x = 1",
            mixedMath.inlines
                .filterIsInstance<MdInline.Math>()
                .single()
                .latex,
        )

        val singleDetails = MarkdownParser.parse("<details><summary>A</summary>B</details>").single() as MdBlock.Details
        assertEquals("A", MarkdownParser.inlinesPlain(singleDetails.summary))
        assertEquals("B", MarkdownParser.plainText(singleDetails.blocks))

        val setextPipe = MarkdownParser.parse("Foo | Bar\n---").single() as MdBlock.Heading
        assertEquals(2, setextPipe.level)
    }

    @Test
    fun streamingModeToleratesUnclosedTailTokens() {
        val blocks = MarkdownParser.parse("Intro **streaming bold\n\n```kt\nval x = 1", streaming = true)
        assertTrue((blocks[0] as MdBlock.Paragraph).inlines.any { it is MdInline.Bold })
        val fence = blocks[1] as MdBlock.CodeFence
        assertFalse(fence.closed)
        assertEquals("kt", fence.language)
    }

    private fun collectInlines(blocks: List<MdBlock>): List<MdInline> {
        val out = mutableListOf<MdInline>()

        fun visit(list: List<MdInline>) {
            for (item in list) {
                out.add(item)
                when (item) {
                    is MdInline.Bold -> visit(item.children)
                    is MdInline.Italic -> visit(item.children)
                    else -> Unit
                }
            }
        }
        for (block in blocks) {
            when (block) {
                is MdBlock.Paragraph -> visit(block.inlines)
                is MdBlock.Heading -> visit(block.inlines)
                is MdBlock.BulletList -> block.items.forEach { collectInlines(it.blocks).let(out::addAll) }
                is MdBlock.OrderedList -> block.items.forEach { collectInlines(it.blocks).let(out::addAll) }
                else -> Unit
            }
        }
        return out
    }
}
