package mini.read

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingProgressTest {
    @Test fun roundingAndEndpoints() {
        assertEquals(69, ReadingProgress.percent(15154, 21962))
        assertEquals(15154L, ReadingProgress.character(69, 21962))
        assertEquals(99, ReadingProgress.percent(21961, 21962))
        assertEquals(100, ReadingProgress.percent(21962, 21962))
        assertEquals(21962L, ReadingProgress.character(100, 21962))
        assertEquals(0L, ReadingProgress.character(0, 21962))
    }

    @Test fun crownUsesSensitivityAndDoesNotStoreMovementAtEndpoints() {
        val crown = ReadingProgress.Crown()
        assertEquals(58, crown.step(-32f, 4, 50))
        assertEquals(42, crown.step(32f, 8, 58))
        assertEquals(100, crown.step(-240f, 8, 42))
        assertEquals(99, crown.step(4f, 4, 100))
        val slow = ReadingProgress.Crown()
        var percent = 50
        repeat(16) { percent = slow.step(-1f, 1, percent) }
        assertEquals(51, percent)
    }

    @Test fun renderedMarkdownOffsetsStayOnTheMatchingSourceLine() {
        val raw = "# Heading\n**bold**\nnext"
        val rendered = "Heading\nbold\nnext"
        assertEquals(raw.indexOf("next"), matchingLineOffset(rendered, raw, rendered.indexOf("next")))
        assertEquals(rendered.indexOf("bold"), matchingLineOffset(raw, rendered, raw.indexOf("**bold**")))
        assertEquals(1, "a🙂b".codePointBoundary(2))
    }

    @Test fun textCharacterIndexHandlesSurrogatesAndMultipleCheckpoints() {
        val empty = TextCharacterIndex.build("")
        assertEquals(0L, empty.totalCharacters)
        assertEquals(0L, empty.characterAtOffset(5))
        assertEquals(0, empty.offsetAtCharacter(5))

        val small = TextCharacterIndex.build("a🙂b")
        assertEquals(3L, small.totalCharacters)
        assertEquals(0L, small.characterAtOffset(0))
        assertEquals(1L, small.characterAtOffset(1))
        assertEquals(1L, small.characterAtOffset(2)) // Inside surrogate pair.
        assertEquals(2L, small.characterAtOffset(3))
        assertEquals(3L, small.characterAtOffset(4))
        assertEquals(1, small.offsetAtCharacter(1))
        assertEquals(3, small.offsetAtCharacter(2))
        assertEquals(4, small.offsetAtCharacter(3))

        val chunk = "中".repeat(9_000) + "🙂".repeat(5_000) + "x".repeat(9_000)
        val indexed = TextCharacterIndex.build(chunk)
        assertEquals(23_000L, indexed.totalCharacters)
        assertEquals(9_000L, indexed.characterAtOffset(9_000))
        assertEquals(9_001L, indexed.characterAtOffset(9_002))
        assertEquals(14_000L, indexed.characterAtOffset(19_000))
        assertEquals(19_000, indexed.offsetAtCharacter(14_000))
        assertEquals(chunk.length, indexed.offsetAtCharacter(23_000))
    }
}
