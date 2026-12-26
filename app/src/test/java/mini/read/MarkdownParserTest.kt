package mini.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun inlineCodeTakesPrecedenceOverFormattingMarkers() {
        val parsed = MarkdownParser.parse("Use `a_b_c` and `**bold**` and `[x](https://a.com)`")
        val line = parsed.lines.single()
        assertEquals("Use a_b_c and **bold** and [x](https://a.com)", line.text)
        assertEquals(3, line.spans.size)
        assertTrue(line.spans.all { it.style == InlineStyle.CODE })
        assertEquals("a_b_c", line.text.substring(line.spans[0].start, line.spans[0].end))
        assertEquals("**bold**", line.text.substring(line.spans[1].start, line.spans[1].end))
        assertEquals("[x](https://a.com)", line.text.substring(line.spans[2].start, line.spans[2].end))
    }

    @Test
    fun underscoresInsideSnakeCaseStayLiteral() {
        val parsed = MarkdownParser.parse("keep foo_bar_baz and _italic_ text")
        val line = parsed.lines.single()
        assertEquals("keep foo_bar_baz and italic text", line.text)
        assertEquals(1, line.spans.size)
        assertEquals(InlineStyle.ITALIC, line.spans[0].style)
        assertEquals("italic", line.text.substring(line.spans[0].start, line.spans[0].end))
    }

    @Test
    fun nestedLinkInsideBoldKeepsAlignedSpanBounds() {
        val parsed = MarkdownParser.parse("**[docs](https://example.com)**")
        val line = parsed.lines.single()
        assertEquals("docs", line.text)
        assertEquals(2, line.spans.size)
        val link = line.spans.first { it.style == InlineStyle.LINK }
        val bold = line.spans.first { it.style == InlineStyle.BOLD }
        assertEquals("docs", line.text.substring(link.start, link.end))
        assertEquals("https://example.com", link.url)
        assertEquals("docs", line.text.substring(bold.start, bold.end))
    }

    @Test
    fun singleLeadingPipeIsNotTreatedAsTable() {
        val parsed = MarkdownParser.parse("| not a table\n| a | b |\n| --- | --- |")
        assertEquals("| not a table", parsed.lines[0].text)
        assertEquals("a     ·     b", parsed.lines[1].text)
        assertEquals("", parsed.lines[2].text)
    }

    @Test
    fun fencedCodeBlocksTrackStateAcrossPagesAndDifferentiateDelimiters() {
        val page1 = MarkdownParser.parse("~~~kotlin\nval x = 1\n```not closing\n")
        assertEquals("~~~", page1.endFence)
        assertFalse(page1.lines[0].inCodeBlock)
        assertTrue(page1.lines[1].inCodeBlock)
        assertTrue(page1.lines[2].inCodeBlock)

        val page2 = MarkdownParser.parse("val y = **2**\n~~~\n**bold**", initialFence = page1.endFence)
        assertNull(page2.endFence)
        assertTrue(page2.lines[0].inCodeBlock)
        assertEquals("val y = **2**", page2.lines[0].text)
        assertFalse(page2.lines[1].inCodeBlock)
        assertFalse(page2.lines[2].inCodeBlock)
        assertEquals("bold", page2.lines[2].text)
        assertEquals(InlineStyle.BOLD, page2.lines[2].spans.single().style)
    }
}
