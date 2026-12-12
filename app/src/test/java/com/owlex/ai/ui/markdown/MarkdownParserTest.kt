package com.owlex.ai.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun headingsParagraphsAndRules() {
        val blocks = MarkdownParser.parse("# Title\nSome text\nmore text\n\n---\n## Next")
        assertEquals(MdBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MdBlock.Paragraph("Some text\nmore text"), blocks[1])
        assertEquals(MdBlock.Rule, blocks[2])
        assertEquals(MdBlock.Heading(2, "Next"), blocks[3])
    }

    @Test
    fun fencedCodeKeepsLanguageAndIndentation() {
        val blocks = MarkdownParser.parse("Run:\n```kotlin\nfun a() {\n    b()\n}\n```\nDone")
        val code = blocks[1] as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("fun a() {\n    b()\n}", code.code)
        assertTrue(code.closed)
        assertEquals(MdBlock.Paragraph("Done"), blocks[2])
    }

    @Test
    fun unclosedFenceWhileStreamingIsStillCode() {
        val code = MarkdownParser.parse("```python\nprint(1)\nprint(2)").single() as MdBlock.Code
        assertEquals("print(1)\nprint(2)", code.code)
        assertFalse(code.closed)
    }

    @Test
    fun nestedListsAndNumbers() {
        val list = MarkdownParser.parse("3. one\n4. two\n   - inner a\n   - inner b\n5. three").single() as MdBlock.ListBlock
        assertTrue(list.ordered)
        assertEquals(3, list.start)
        assertEquals(3, list.items.size)
        val inner = list.items[1].blocks[1] as MdBlock.ListBlock
        assertFalse(inner.ordered)
        assertEquals(2, inner.items.size)
    }

    @Test
    fun listsSeparatedByBlankLinesStayOneList() {
        val list = MarkdownParser.parse("- a\n\n- b\n\n- c").single() as MdBlock.ListBlock
        assertEquals(3, list.items.size)
    }

    @Test
    fun taskItems() {
        val list = MarkdownParser.parse("- [x] done\n- [ ] todo").single() as MdBlock.ListBlock
        assertEquals(true, list.items[0].checked)
        assertEquals(false, list.items[1].checked)
        assertEquals(MdBlock.Paragraph("todo"), list.items[1].blocks.single())
    }

    @Test
    fun tablesWithAlignment() {
        val table = MarkdownParser.parse("| Name | Size |\n|:--|--:|\n| a | 1 |\n| `b|c` | 2 |").single() as MdBlock.Table
        assertEquals(listOf("Name", "Size"), table.header)
        assertEquals(listOf(Align.Start, Align.End), table.aligns)
        assertEquals(listOf("`b|c`", "2"), table.rows[1])
    }

    @Test
    fun quotesHoldBlocks() {
        val quote = MarkdownParser.parse("> **Note**\n> - point").single() as MdBlock.Quote
        assertEquals(2, quote.blocks.size)
    }

    @Test
    fun inlineStylesAndUnclosedMarkers() {
        val colors = InlineColors(
            androidx.compose.ui.graphics.Color.Black,
            androidx.compose.ui.graphics.Color.White,
            androidx.compose.ui.graphics.Color.Blue
        )
        assertEquals("bold and italic", InlineMarkdown.render("**bold** and *italic*", colors).text)
        assertEquals("snake_case_name stays", InlineMarkdown.render("snake_case_name stays", colors).text)
        assertEquals("**half written", InlineMarkdown.render("**half written", colors).text)
        assertEquals("see docs here", InlineMarkdown.render("see [docs](https://x.y) here", colors).text)
    }
}
