package com.termux.agent

import com.termux.agent.presentation.MarkdownHeader
import com.termux.agent.presentation.MarkdownParagraph
import com.termux.agent.presentation.MarkdownCodeBlock
import com.termux.agent.presentation.MarkdownBulletItem
import com.termux.agent.presentation.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownRendererTest {

    @Test
    fun parseHeadersAndParagraphs() {
        val markdown = """
            # Header 1
            This is a normal paragraph with **bold** text.
            
            ## Header 2
            Another paragraph with *italic* words.
            
            ### Header 3
        """.trimIndent()

        val blocks = MarkdownParser.parse(markdown)
        assertEquals(5, blocks.size)

        assertTrue(blocks[0] is MarkdownHeader)
        val h1 = blocks[0] as MarkdownHeader
        assertEquals(1, h1.level)
        assertEquals("Header 1", h1.text)

        assertTrue(blocks[1] is MarkdownParagraph)
        val p1 = blocks[1] as MarkdownParagraph
        assertEquals("This is a normal paragraph with **bold** text.", p1.text)

        assertTrue(blocks[2] is MarkdownHeader)
        val h2 = blocks[2] as MarkdownHeader
        assertEquals(2, h2.level)
        assertEquals("Header 2", h2.text)

        assertTrue(blocks[3] is MarkdownParagraph)

        assertTrue(blocks[4] is MarkdownHeader)
        val h3 = blocks[4] as MarkdownHeader
        assertEquals(3, h3.level)
        assertEquals("Header 3", h3.text)
    }

    @Test
    fun parseFencedCodeBlock() {
        val markdown = """
            Prefix text
            ```kotlin
            fun main() {
                println("Hello Termux")
            }
            ```
            Suffix text
        """.trimIndent()

        val blocks = MarkdownParser.parse(markdown)
        assertEquals(3, blocks.size)

        assertTrue(blocks[0] is MarkdownParagraph)
        assertTrue(blocks[1] is MarkdownCodeBlock)
        val code = blocks[1] as MarkdownCodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("fun main() {\n    println(\"Hello Termux\")\n}", code.code)

        assertTrue(blocks[2] is MarkdownParagraph)
    }

    @Test
    fun parseBulletList() {
        val markdown = """
            Features:
            - Item one
            - Item two with `code`
            * Item three
        """.trimIndent()

        val blocks = MarkdownParser.parse(markdown)
        assertEquals(4, blocks.size)

        assertTrue(blocks[0] is MarkdownParagraph)
        assertTrue(blocks[1] is MarkdownBulletItem)
        assertEquals("Item one", (blocks[1] as MarkdownBulletItem).text)

        assertTrue(blocks[2] is MarkdownBulletItem)
        assertEquals("Item two with `code`", (blocks[2] as MarkdownBulletItem).text)

        assertTrue(blocks[3] is MarkdownBulletItem)
        assertEquals("Item three", (blocks[3] as MarkdownBulletItem).text)
    }

    @Test
    fun parseInlineFormatting() {
        val raw = "Hello `code` and **bold** and *italic* end."
        val annotated = MarkdownParser.parseInline(raw)
        assertEquals("Hello code and bold and italic end.", annotated.text)
        assertEquals(3, annotated.spanStyles.size)
    }
}
