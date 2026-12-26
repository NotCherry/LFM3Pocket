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
    }

    @Test
    fun parseFailureFallsBackToPlainParagraph() {
        // Unbalanced constructs still return a usable tree (no throw).
        val blocks = MarkdownParser.parse("**not closed and [broken](link")
        assertFalse(blocks.isEmpty())
        assertNotNull(MarkdownParser.plainText(blocks))
    }

    @Test
    fun indentedCodeFencesAndInsideLists() {
        val md = """
            1. First step
               ```kotlin
               fun greet() {
                   println("hi")
               }
               ```
            2. Second step
        """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        val ordered = blocks.filterIsInstance<MdBlock.OrderedList>()
        assertEquals(2, ordered.size)
        assertEquals(1, ordered[0].startNumber)
        assertEquals(2, ordered[1].startNumber)
        assertTrue(MarkdownParser.plainText(listOf(ordered[1])).startsWith("2. "))
        val code = blocks.filterIsInstance<MdBlock.CodeFence>().single()
        assertEquals("kotlin", code.language)
        assertEquals("fun greet() {\n    println(\"hi\")\n}", code.code)
    }

    @Test
    fun indentedFenceWithZeroToThreeSpacesAndFourSpacesNotFence() {
        for (spaces in 0..3) {
            val pad = " ".repeat(spaces)
            val md = "$pad```py\n${pad}x = 1\n${pad}  y = 2\n$pad```"
            val code = MarkdownParser.parse(md).filterIsInstance<MdBlock.CodeFence>().single()
            assertEquals("py", code.language)
            assertEquals("x = 1\n  y = 2", code.code)
        }
        val fourSpaces = "    ```py\n    x = 1\n    ```"
        assertTrue(MarkdownParser.parse(fourSpaces).none { it is MdBlock.CodeFence })
    }

    @Test
    fun streamingPartialFenceOpenersDoNotEmitEmptyInlineCode() {
        val cases = listOf(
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
            val blocks = MarkdownParser.parse(src)
            val allInlines = collectInlines(blocks)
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
    fun asciiAndPipeTablesPreserveNewlinesWhileProseSoftWraps() {
        val pipeTable = """
            | Name | Score |
            | --- | --- |
            | Ada | 10 |
        """.trimIndent()
        val pipeBlocks = MarkdownParser.parse(pipeTable)
        assertEquals(1, pipeBlocks.size)
        assertEquals(pipeTable, MarkdownParser.plainText(pipeBlocks))

        val boxTable = """
            +------+-------+
            | Ada  | 10    |
            +------+-------+
        """.trimIndent()
        val boxBlocks = MarkdownParser.parse(boxTable)
        assertEquals(1, boxBlocks.size)
        assertEquals(boxTable, MarkdownParser.plainText(boxBlocks))

        val twoColTable = """
            Col A | Col B
            --- | ---
            1 | 2
        """.trimIndent()
        val twoColBlocks = MarkdownParser.parse(twoColTable)
        assertEquals(1, twoColBlocks.size)
        assertEquals(twoColTable, MarkdownParser.plainText(twoColBlocks))

        val prose = "This is a soft wrapped\nparagraph line."
        val proseBlocks = MarkdownParser.parse(prose)
        assertEquals("This is a soft wrapped paragraph line.", MarkdownParser.plainText(proseBlocks))
    }

    @Test
    fun unclosedStreamingMarkersDoNotHangOrThrow() {
        val unclosed = "[link](url".repeat(500) + "**" + "*".repeat(500) + "`".repeat(3)
        val blocks = MarkdownParser.parse(unclosed)
        assertFalse(blocks.isEmpty())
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
                is MdBlock.BulletList -> block.items.forEach(::visit)
                is MdBlock.OrderedList -> block.items.forEach(::visit)
                is MdBlock.CodeFence -> Unit
            }
        }
        return out
    }
}
