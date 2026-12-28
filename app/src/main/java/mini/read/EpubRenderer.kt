package mini.read

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View

internal class CallbackSpan(
    private val linkColor: Int,
    private val onTap: () -> Unit,
) : ClickableSpan() {
    override fun onClick(widget: View) = onTap()

    override fun updateDrawState(ds: TextPaint) {
        ds.color = linkColor
        ds.isUnderlineText = true
    }
}

internal object EpubRenderer {
    fun render(
        context: Context,
        chunk: EpubChunk,
        accentColor: Int,
        codeBackground: Int,
        onImageClick: (zipPath: String) -> Unit,
        onInternalLinkClick: (href: String) -> Unit,
    ): SpannableStringBuilder {
        val linkError = context.getString(R.string.link_open_error)
        val output = SpannableStringBuilder(chunk.text)
        val len = output.length
        for (span in chunk.spans) {
            val s = span.start.coerceIn(0, len)
            val e = span.end.coerceIn(s, len)
            if (e <= s) continue
            when (span.type) {
                EpubSpanType.HEADING_LARGE -> {
                    output.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(RelativeSizeSpan(1.14f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(ForegroundColorSpan(accentColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.HEADING_SMALL -> {
                    output.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(RelativeSizeSpan(1.07f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(ForegroundColorSpan(accentColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.BOLD -> {
                    output.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.ITALIC -> {
                    output.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.STRIKE -> {
                    output.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.CODE -> {
                    output.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(BackgroundColorSpan(codeBackground), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.QUOTE -> {
                    output.setSpan(ForegroundColorSpan(accentColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(BackgroundColorSpan(codeBackground), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.EXTERNAL_LINK -> {
                    output.setSpan(SafeUrlSpan(span.target, linkError), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(ForegroundColorSpan(accentColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                EpubSpanType.INTERNAL_LINK -> {
                    output.setSpan(
                        CallbackSpan(accentColor) { onInternalLinkClick(span.target) },
                        s,
                        e,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                EpubSpanType.IMAGE -> {
                    output.setSpan(
                        CallbackSpan(accentColor) { onImageClick(span.target) },
                        s,
                        e,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
        }
        return output
    }
}
