package com.crestide.ui

import com.crestide.ui.components.extensions.MarkdownBlock
import com.crestide.ui.components.extensions.parseMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Block-level parser tests for the extension README renderer. Rendering
 * (spans, links) is Compose UI and not covered here; these pin the
 * document structure and malformed-input degradation of [parseMarkdown].
 */
class ExtensionMarkdownParserTest {

    @Test
    fun `atx headings and paragraphs`() {
        val blocks = parseMarkdown("# Title\n\nSome **bold** text.\n\n## Sub\n")
        assertEquals(3, blocks.size)
        assertEquals(MarkdownBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MarkdownBlock.Paragraph("Some **bold** text."), blocks[1])
        assertEquals(MarkdownBlock.Heading(2, "Sub"), blocks[2])
    }

    @Test
    fun `setext headings`() {
        val blocks = parseMarkdown("Big Title\n===\n\nSmall Title\n---\n")
        assertEquals(MarkdownBlock.Heading(1, "Big Title"), blocks[0])
        assertEquals(MarkdownBlock.Heading(2, "Small Title"), blocks[1])
    }

    @Test
    fun `thematic break after a blank line is a rule, not a heading`() {
        val blocks = parseMarkdown("Text.\n\n---\n\nMore.\n")
        assertEquals(3, blocks.size)
        assertEquals(MarkdownBlock.Paragraph("Text."), blocks[0])
        assertEquals(MarkdownBlock.HorizontalRule, blocks[1])
        assertEquals(MarkdownBlock.Paragraph("More."), blocks[2])
    }

    @Test
    fun `fenced code block keeps lines verbatim and reports language`() {
        val blocks = parseMarkdown("```kotlin\nval x = 1\nval y = 2\n```\n")
        assertEquals(1, blocks.size)
        val code = blocks[0] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\nval y = 2", code.code)
    }

    @Test
    fun `unterminated fence runs to end of input instead of throwing`() {
        val blocks = parseMarkdown("```\nforever unfinished")
        assertEquals(1, blocks.size)
        assertEquals(MarkdownBlock.CodeBlock(null, "forever unfinished"), blocks[0])
    }

    @Test
    fun `unordered and ordered list items keep nesting and numbers`() {
        val blocks = parseMarkdown("- one\n- two\n  - nested\n1. first\n2. second\n")
        assertEquals(1, blocks.size)
        val items = (blocks[0] as MarkdownBlock.ListBlock).items
        assertEquals(5, items.size)
        assertEquals("one", items[0].text)
        assertEquals(0, items[0].indentLevel)
        assertEquals(1, items[2].indentLevel)
        assertEquals(1, items[3].orderedNumber)
        assertEquals(2, items[4].orderedNumber)
    }

    @Test
    fun `table header separator and rows are parsed`() {
        val blocks = parseMarkdown("| Name | Value |\n| --- | ---: |\n| a | 1 |\n| b | 2 |\n")
        assertEquals(1, blocks.size)
        val table = blocks[0] as MarkdownBlock.TableBlock
        assertEquals(listOf("Name", "Value"), table.header)
        assertEquals(listOf(listOf("a", "1"), listOf("b", "2")), table.rows)
    }

    @Test
    fun `blockquote lines join into one block`() {
        val blocks = parseMarkdown("> first line\n> second line\n")
        assertEquals(1, blocks.size)
        assertEquals(MarkdownBlock.Blockquote("first line second line"), blocks[0])
    }

    @Test
    fun `standalone image line becomes an image block`() {
        val blocks = parseMarkdown("![logo](images/logo.png)\n")
        assertEquals(1, blocks.size)
        assertEquals(MarkdownBlock.ImageBlock("logo", "images/logo.png"), blocks[0])
    }

    @Test
    fun `inline image inside a sentence stays a paragraph`() {
        val blocks = parseMarkdown("See ![icon](icon.png) above.\n")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
    }

    @Test
    fun `paragraph stops before the next block without a blank line`() {
        val blocks = parseMarkdown("intro text\n# Heading\n")
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
        assertTrue(blocks[1] is MarkdownBlock.Heading)
    }
}
