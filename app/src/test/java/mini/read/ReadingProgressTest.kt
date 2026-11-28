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
}
