package mini.read

import java.io.File
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixturesTest {
    private fun fixtureFile(name: String): File {
        val candidates = listOf(
            File("../test/fixtures/$name"),
            File("test/fixtures/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture not found: $name (cwd=${File(".").absolutePath})")
    }

    @Test
    fun textFixtureReconstructsAndIndexesWithoutDrift() {
        val file = fixtureFile("Txt_Test.txt")
        val expected = file.readText(StandardCharsets.UTF_8)
        val reader = FilePageReader(file)
        val pages = mutableListOf<Page>()
        var cursor = 0L
        while (cursor < reader.length()) {
            val page = reader.readPage(cursor)
            pages += page
            assertTrue("Expected forward progress from $cursor", page.nextStart > cursor)
            cursor = page.nextStart
        }
        assertEquals(expected, pages.joinToString("") { it.text })

        val index = Utf8CharacterIndex.build(file)
        assertEquals(expected.codePointCount(0, expected.length).toLong(), index.totalCharacters)
        assertEquals(file.length(), index.byteAtCharacter(index.totalCharacters))
    }

    @Test
    fun markdownFixtureParsesCleanlyAndPreservesLineCount() {
        val file = fixtureFile("Markdown_Test.md")
        val raw = file.readText(StandardCharsets.UTF_8)
        val parsed = MarkdownParser.parse(raw)
        assertNull("Expected balanced fenced code blocks in fixture", parsed.endFence)
        assertEquals(raw.split('\n').size, parsed.lines.size)
        assertTrue("Expected at least one code block line", parsed.lines.any { it.inCodeBlock })
    }
}
