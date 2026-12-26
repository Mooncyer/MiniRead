package mini.read

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.View
import android.widget.Toast

internal enum class InlineStyle { BOLD, ITALIC, STRIKE, CODE, LINK }

internal data class StyledSpan(val style: InlineStyle, val start: Int, val end: Int, val url: String? = null)

internal data class ParsedMarkdownLine(
    val text: String,
    val headingLevel: Int = 0,
    val quote: Boolean = false,
    val inCodeBlock: Boolean = false,
    val spans: List<StyledSpan> = emptyList(),
)

internal data class ParsedMarkdownPage(
    val lines: List<ParsedMarkdownLine>,
    val endFence: String?,
) {
    val endsInCodeBlock: Boolean get() = endFence != null
}

/**
 * Pure-Kotlin Markdown parser used by both runtime rendering and JVM unit tests.
 * Inline code spans are tokenized first so markers inside backticks are preserved verbatim.
 */
internal object MarkdownParser {
    private val HORIZONTAL_RULE = Regex("\\s*(---+|\\*\\*\\*+|___+)\\s*")
    private val HEADING_PREFIX = Regex("^\\s*(#{1,6})\\s+")
    private val TASK_PREFIX = Regex("^\\s*[-*+]\\s+\\[([ xX])]\\s+")
    private val BULLET_PREFIX = Regex("^\\s*[-*+]\\s+")
    private val ORDERED_PREFIX = Regex("^\\s*(\\d+[.)])\\s+")
    private val TABLE_SEPARATOR = Regex(":?-{2,}:?")
    private val FENCE_MARKER = Regex("^\\s{0,3}(```|~~~)")

    private val INLINE_CODE = Regex("`([^`]+)`")
    private val LINK = Regex("\\[([^]]+)]\\((https?://[^)]+)\\)")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*")
    private val ITALIC_STAR = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)")
    private val ITALIC_UNDER = Regex("(?<![\\p{L}\\p{N}_])_([^_\\n]+)_(?![\\p{L}\\p{N}_])")
    private val STRIKE = Regex("~~(.+?)~~")

    /** Returns the fence delimiter (` ``` ` or `~~~`) if [line] opens/closes a fenced code block. */
    fun fenceToken(line: String): String? = FENCE_MARKER.find(line.trimEnd('\r'))?.groupValues?.get(1)

    fun isInsideCodeBlockAfter(text: String, startsInCodeBlock: Boolean): Boolean =
        updateFenceState(text, if (startsInCodeBlock) "```" else null) != null

    fun updateFenceState(text: String, initialFence: String?): String? {
        var activeFence = initialFence
        var lineStart = 0
        while (lineStart <= text.length) {
            val newline = text.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) text.length else newline
            val line = text.substring(lineStart, lineEnd).trimEnd('\r')
            val token = fenceToken(line)
            if (token != null) {
                activeFence = when {
                    activeFence == null -> token
                    activeFence == token && line.trimStart().removePrefix(token).isBlank() -> null
                    else -> activeFence
                }
            }
            if (newline < 0) break
            lineStart = newline + 1
        }
        return activeFence
    }

    fun parse(text: String, initialFence: String? = null): ParsedMarkdownPage {
        var activeFence = initialFence
        val rawLines = text.split('\n')
        val output = ArrayList<ParsedMarkdownLine>(rawLines.size)

        for (rawLine in rawLines) {
            var line = rawLine.trimEnd('\r')
            val token = fenceToken(line)
            if (token != null) {
                if (activeFence == null) {
                    activeFence = token
                    output += ParsedMarkdownLine("")
                    continue
                } else if (activeFence == token && line.trimStart().removePrefix(token).isBlank()) {
                    activeFence = null
                    output += ParsedMarkdownLine("")
                    continue
                }
            }

            if (activeFence != null) {
                output += ParsedMarkdownLine(line, inCodeBlock = true)
                continue
            }

            var headingLevel = 0
            var quote = false
            val trimmedStart = line.trimStart()
            when {
                HORIZONTAL_RULE.matches(line) -> line = ""
                trimmedStart.startsWith(">") -> {
                    quote = true
                    line = trimmedStart.removePrefix(">").removePrefix(" ")
                }
                HEADING_PREFIX.containsMatchIn(line) -> {
                    val match = HEADING_PREFIX.find(line)!!
                    headingLevel = match.groupValues[1].length
                    line = line.removeRange(match.range)
                }
                TASK_PREFIX.containsMatchIn(line) -> {
                    val match = TASK_PREFIX.find(line)!!
                    val checked = match.groupValues[1].equals("x", ignoreCase = true)
                    line = (if (checked) "✓  " else "□  ") + line.removeRange(match.range)
                }
                BULLET_PREFIX.containsMatchIn(line) -> {
                    val match = BULLET_PREFIX.find(line)!!
                    line = "•  " + line.removeRange(match.range)
                }
                ORDERED_PREFIX.containsMatchIn(line) -> {
                    val match = ORDERED_PREFIX.find(line)!!
                    line = match.groupValues[1] + "  " + line.removeRange(match.range)
                }
                isTableRow(trimmedStart) -> {
                    val cells = trimmedStart.trim().trim('|').split('|').map { it.trim() }
                    line = if (cells.isNotEmpty() && cells.all { it.isEmpty() || TABLE_SEPARATOR.matches(it) }) {
                        ""
                    } else {
                        cells.filter { it.isNotEmpty() }.joinToString("     ·     ")
                    }
                }
            }

            val (rendered, spans) = parseInline(line)
            output += ParsedMarkdownLine(
                text = rendered,
                headingLevel = headingLevel,
                quote = quote,
                inCodeBlock = false,
                spans = spans,
            )
        }
        return ParsedMarkdownPage(output, endFence = activeFence)
    }

    private fun isTableRow(trimmedStart: String): Boolean {
        if (!trimmedStart.startsWith("|")) return false
        return trimmedStart.indexOf('|', 1) >= 0
    }

    private fun parseInline(input: String): Pair<String, List<StyledSpan>> {
        if (input.isEmpty()) return "" to emptyList()
        val builder = StringBuilder(input.length)
        val spans = mutableListOf<StyledSpan>()
        var cursor = 0

        for (codeMatch in INLINE_CODE.findAll(input)) {
            if (codeMatch.range.first > cursor) {
                appendProse(input.substring(cursor, codeMatch.range.first), builder, spans)
            }
            val codeText = codeMatch.groupValues[1]
            val start = builder.length
            builder.append(codeText)
            if (codeText.isNotEmpty()) {
                spans += StyledSpan(InlineStyle.CODE, start, builder.length)
            }
            cursor = codeMatch.range.last + 1
        }
        if (cursor < input.length) {
            appendProse(input.substring(cursor), builder, spans)
        }
        return builder.toString() to spans
    }

    private fun appendProse(segment: String, output: StringBuilder, outputSpans: MutableList<StyledSpan>) {
        if (segment.isEmpty()) return
        val baseOffset = output.length
        val work = StringBuilder(segment)
        val localSpans = mutableListOf<StyledSpan>()

        fun applyPattern(regex: Regex, style: InlineStyle, openLen: Int, closeLen: Int, isLink: Boolean = false) {
            val matches = regex.findAll(work.toString()).toList().asReversed()
            for (match in matches) {
                val content = match.groups[1] ?: continue
                val url = if (isLink) match.groups[2]?.value else null
                val rawStart = match.range.first
                val rawEnd = match.range.last + 1
                val contentStart = content.range.first
                val contentEnd = content.range.last + 1
                val contentLen = contentEnd - contentStart
                if (contentLen <= 0) continue

                val removedBefore = if (isLink) contentStart - rawStart else openLen
                val removedAfter = if (isLink) rawEnd - contentEnd else closeLen

                // Shift existing spans recorded after the deletions.
                for (i in localSpans.indices) {
                    val existing = localSpans[i]
                    val s = shiftIndex(existing.start, rawStart, removedBefore, contentEnd, removedAfter)
                    val e = shiftIndex(existing.end, rawStart, removedBefore, contentEnd, removedAfter)
                    if (e > s) {
                        localSpans[i] = existing.copy(start = s, end = e)
                    } else {
                        localSpans[i] = existing.copy(start = s, end = s)
                    }
                }
                work.delete(rawEnd - removedAfter, rawEnd)
                work.delete(rawStart, rawStart + removedBefore)
                localSpans += StyledSpan(style, rawStart, rawStart + contentLen, url)
            }
        }

        applyPattern(LINK, InlineStyle.LINK, openLen = 0, closeLen = 0, isLink = true)
        applyPattern(BOLD, InlineStyle.BOLD, openLen = 2, closeLen = 2)
        applyPattern(ITALIC_STAR, InlineStyle.ITALIC, openLen = 1, closeLen = 1)
        applyPattern(ITALIC_UNDER, InlineStyle.ITALIC, openLen = 1, closeLen = 1)
        applyPattern(STRIKE, InlineStyle.STRIKE, openLen = 2, closeLen = 2)

        output.append(work)
        for (span in localSpans) {
            if (span.end > span.start) {
                outputSpans += span.copy(start = baseOffset + span.start, end = baseOffset + span.end)
            }
        }
    }

    private fun shiftIndex(pos: Int, rawStart: Int, removedBefore: Int, contentEnd: Int, removedAfter: Int): Int = when {
        pos <= rawStart -> pos
        pos <= rawStart + removedBefore -> rawStart
        pos <= contentEnd -> pos - removedBefore
        pos <= contentEnd + removedAfter -> contentEnd - removedBefore
        else -> pos - removedBefore - removedAfter
    }
}

internal class SafeUrlSpan(url: String, private val errorMessage: String) : URLSpan(url) {
    override fun onClick(widget: View) {
        try {
            super.onClick(widget)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(widget.context, errorMessage, Toast.LENGTH_SHORT).show()
        }
    }
}

internal object MarkdownRenderer {
    fun render(
        context: Context,
        text: String,
        initialFence: String?,
        headingColor: Int,
        codeBackground: Int,
    ): SpannableStringBuilder {
        val parsed = MarkdownParser.parse(text, initialFence)
        val linkError = context.getString(R.string.link_open_error)
        val output = SpannableStringBuilder()
        parsed.lines.forEachIndexed { index, line ->
            val rendered = SpannableStringBuilder(line.text)
            if (line.inCodeBlock) {
                if (rendered.isNotEmpty()) {
                    rendered.setSpan(TypefaceSpan("monospace"), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(BackgroundColorSpan(codeBackground), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else {
                for (span in line.spans) {
                    val s = span.start.coerceIn(0, rendered.length)
                    val e = span.end.coerceIn(s, rendered.length)
                    if (e <= s) continue
                    when (span.style) {
                        InlineStyle.BOLD -> rendered.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        InlineStyle.ITALIC -> rendered.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        InlineStyle.STRIKE -> rendered.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        InlineStyle.CODE -> {
                            rendered.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            rendered.setSpan(BackgroundColorSpan(codeBackground), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        InlineStyle.LINK -> span.url?.let { url ->
                            rendered.setSpan(SafeUrlSpan(url, linkError), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            rendered.setSpan(ForegroundColorSpan(headingColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                }
                if (line.headingLevel > 0 && rendered.isNotEmpty()) {
                    rendered.setSpan(StyleSpan(Typeface.BOLD), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(
                        RelativeSizeSpan(if (line.headingLevel <= 2) 1.14f else 1.07f),
                        0,
                        rendered.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    rendered.setSpan(ForegroundColorSpan(headingColor), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (line.quote && rendered.isNotEmpty()) {
                    rendered.setSpan(ForegroundColorSpan(headingColor), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    rendered.setSpan(BackgroundColorSpan(codeBackground), 0, rendered.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            output.append(rendered)
            if (index < parsed.lines.lastIndex) output.append('\n')
        }
        return output
    }
}
