package mini.read

import android.graphics.Color
import android.text.TextUtils
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import mini.ui.MiniTransitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MiniReadInstrumentedTest {
    @Test
    fun headerConfiguresTruncationAndTitleClickOnMiniUi013() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val ui = MiniReadUi(context, dark = true)
            var clicked = false
            val header = ui.header(
                title = "A very long document title for a watch screen",
                maxLines = 2,
                onTitleClick = { clicked = true },
            )
            assertTrue(header is LinearLayout)
            val title = (header as LinearLayout).getChildAt(0) as TextView
            assertEquals(2, title.maxLines)
            assertEquals(TextUtils.TruncateAt.END, title.ellipsize)
            assertTrue(title.performClick())
            assertTrue(clicked)
        }
    }

    @Test
    fun miniTransitionsSettleDurationClampsProperly() {
        assertEquals(200L, MiniTransitions.settleDuration(remaining = 200f, span = 200f, fullMs = 200L, minMs = 45L))
        assertEquals(45L, MiniTransitions.settleDuration(remaining = 1f, span = 200f, fullMs = 200L, minMs = 45L))
        assertEquals(0L, MiniTransitions.settleDuration(remaining = 100f, span = 200f, fullMs = 0L, minMs = 45L))
    }

    @Test
    fun markdownRendererUsesSafeUrlSpanAndPreservesInlineCode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rendered = MarkdownRenderer.render(
            context = context,
            text = "Read [docs](https://example.com) and run `a_b_c`",
            initialFence = null,
            headingColor = Color.CYAN,
            codeBackground = Color.DKGRAY,
        )
        val urls = rendered.getSpans(0, rendered.length, SafeUrlSpan::class.java)
        assertEquals(1, urls.size)
        assertEquals("https://example.com", urls[0].url)
        assertTrue(rendered.toString().contains("a_b_c"))
    }

    @Test
    fun epubRendererBindsImageAndInternalLinkCallbacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var imagePath = ""
        var internalHref = ""
        val chunk = EpubChunk(
            startChar = 0L,
            charCount = 12L,
            text = "[Pic] [Next]",
            spans = listOf(
                EpubSpan(EpubSpanType.IMAGE, 0, 5, "OEBPS/pic.png"),
                EpubSpan(EpubSpanType.INTERNAL_LINK, 6, 12, "OEBPS/ch2.xhtml"),
            ),
        )
        val rendered = EpubRenderer.render(
            context = context,
            chunk = chunk,
            accentColor = Color.CYAN,
            codeBackground = Color.DKGRAY,
            onImageClick = { imagePath = it },
            onInternalLinkClick = { internalHref = it },
        )
        val spans = rendered.getSpans(0, rendered.length, CallbackSpan::class.java)
        assertEquals(2, spans.size)
        spans[0].onClick(TextView(context))
        spans[1].onClick(TextView(context))
        assertEquals("OEBPS/pic.png", imagePath)
        assertEquals("OEBPS/ch2.xhtml", internalHref)
        assertEquals("image/png", EpubImageProvider.mimeTypeFor("pic.png"))
        assertEquals("image/jpeg", EpubImageProvider.mimeTypeFor("cover.JPEG"))
    }
}
