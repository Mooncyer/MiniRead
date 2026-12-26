package mini.read

import android.graphics.Color
import android.text.TextUtils
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MiniReadInstrumentedTest {
    @Test
    fun headerConfiguresTruncationOnMiniUi011() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val ui = MiniReadUi(context, dark = true)
            val header = ui.header("A very long document title for a watch screen", maxLines = 2)
            assertTrue(header is LinearLayout)
            val title = (header as LinearLayout).getChildAt(0) as TextView
            assertEquals(2, title.maxLines)
            assertEquals(TextUtils.TruncateAt.END, title.ellipsize)
        }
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
}
