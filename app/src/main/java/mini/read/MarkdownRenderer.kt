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

internal class StyledSpan(val style: InlineStyle, var start: Int, var end: Int, val url: String? = null)

internal class ParsedMarkdownLine(
    val text: String,
    val headingLevel: Int = 0,
    val quote: Boolean = false,
    val inCodeBlock: Boolean = false,
    val spans: List<StyledSpan> = emptyList(),
)

internal class ParsedMarkdownPage(
    val lines: List<ParsedMarkdownLine>,
    val endFence: String?,
) {
    val endsInCodeBlock: Boolean get() = endFence != null
}

/**
 * Pure-Kotlin regex-free Markdown parser used by both runtime rendering and JVM unit tests.
 * Inline code spans are tokenized first so markers inside backticks are preserved verbatim.
 */
internal object MarkdownParser {
    private class MatchRange(
        val rawStart: Int,
        val rawEnd: Int,
        val contentStart: Int,
        val contentEnd: Int,
        val url: String? = null,
    )

    /** Returns the fence delimiter (` ``` ` or `~~~`) if [line] opens/closes a fenced code block. */
    fun fenceToken(line: String): String? {
        val len = line.length
        var i = 0
        while (i < len && i < 3 && line[i].isWhitespace()) i++
        if (i + 3 > len) return null
        val c = line[i]
        if ((c == '`' || c == '~') && line[i + 1] == c && line[i + 2] == c) {
            return if (c == '`') "```" else "~~~"
        }
        return null
    }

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
                    output.add(ParsedMarkdownLine(""))
                    continue
                } else if (activeFence == token && line.trimStart().removePrefix(token).isBlank()) {
                    activeFence = null
                    output.add(ParsedMarkdownLine(""))
                    continue
                }
            }

            if (activeFence != null) {
                output.add(ParsedMarkdownLine(line, inCodeBlock = true))
                continue
            }

            var headingLevel = 0
            var quote = false
            val trimmedStart = line.trimStart()
            val leadSpaces = line.length - trimmedStart.length

            if (isHorizontalRule(trimmedStart)) {
                line = ""
            } else if (trimmedStart.startsWith('>')) {
                quote = true
                line = trimmedStart.substring(1).removePrefix(" ")
            } else {
                val h = matchHeading(trimmedStart)
                if (h > 0) {
                    headingLevel = h
                    var end = h
                    while (end < trimmedStart.length && trimmedStart[end].isWhitespace()) end++
                    line = trimmedStart.substring(end)
                } else {
                    val taskEnd = matchTaskEnd(trimmedStart)
                    if (taskEnd > 0) {
                        val mark = trimmedStart[taskEnd - 2]
                        val checked = mark == 'x' || mark == 'X'
                        var end = taskEnd
                        while (end < trimmedStart.length && trimmedStart[end].isWhitespace()) end++
                        line = (if (checked) "✓  " else "□  ") + trimmedStart.substring(end)
                    } else if (isBulletPrefix(trimmedStart)) {
                        var end = 1
                        while (end < trimmedStart.length && trimmedStart[end].isWhitespace()) end++
                        line = "•  " + trimmedStart.substring(end)
                    } else {
                        val orderedEnd = matchOrderedPrefix(trimmedStart)
                        if (orderedEnd > 0) {
                            val marker = trimmedStart.substring(0, orderedEnd)
                            var end = orderedEnd
                            while (end < trimmedStart.length && trimmedStart[end].isWhitespace()) end++
                            line = marker + "  " + trimmedStart.substring(end)
                        } else if (trimmedStart.startsWith('|') && trimmedStart.indexOf('|', 1) >= 0) {
                            val trimmed = trimmedStart.trim().trim('|')
                            val rawCells = trimmed.split('|')
                            var allSep = true
                            val nonEmpty = ArrayList<String>(rawCells.size)
                            for (rc in rawCells) {
                                val cell = rc.trim()
                                if (cell.isNotEmpty()) {
                                    nonEmpty.add(cell)
                                    if (!isTableSeparator(cell)) allSep = false
                                }
                            }
                            line = if (allSep) "" else nonEmpty.joinToString("     ·     ")
                        } else if (leadSpaces == 0) {
                            // Keep line as-is.
                        }
                    }
                }
            }

            val spans = ArrayList<StyledSpan>()
            val rendered = parseInline(line, spans)
            output.add(
                ParsedMarkdownLine(
                    text = rendered,
                    headingLevel = headingLevel,
                    quote = quote,
                    inCodeBlock = false,
                    spans = spans,
                ),
            )
        }
        return ParsedMarkdownPage(output, endFence = activeFence)
    }

    private fun isHorizontalRule(s: String): Boolean {
        val t = s.trimEnd()
        if (t.length < 3) return false
        val ch = t[0]
        if (ch != '-' && ch != '*' && ch != '_') return false
        for (i in 1 until t.length) {
            if (t[i] != ch) return false
        }
        return true
    }

    private fun matchHeading(s: String): Int {
        var i = 0
        while (i < s.length && i < 6 && s[i] == '#') i++
        if (i == 0 || i >= s.length || !s[i].isWhitespace()) return 0
        return i
    }

    private fun matchTaskEnd(s: String): Int {
        if (s.length < 6) return -1
        val b = s[0]
        if (b != '-' && b != '*' && b != '+') return -1
        var i = 1
        val spStart = i
        while (i < s.length && s[i].isWhitespace()) i++
        if (i == spStart || i + 3 >= s.length) return -1
        if (s[i] != '[' || s[i + 2] != ']') return -1
        val m = s[i + 1]
        if (m != ' ' && m != 'x' && m != 'X') return -1
        if (!s[i + 3].isWhitespace()) return -1
        return i + 3
    }

    private fun isBulletPrefix(s: String): Boolean {
        if (s.length < 2) return false
        val b = s[0]
        return (b == '-' || b == '*' || b == '+') && s[1].isWhitespace()
    }

    private fun matchOrderedPrefix(s: String): Int {
        var i = 0
        while (i < s.length && s[i] in '0'..'9') i++
        if (i == 0 || i + 1 >= s.length) return -1
        val punct = s[i]
        if (punct != '.' && punct != ')') return -1
        return if (s[i + 1].isWhitespace()) i + 1 else -1
    }

    private fun isTableSeparator(cell: String): Boolean {
        var start = 0
        var end = cell.length
        if (start < end && cell[start] == ':') start++
        if (end > start && cell[end - 1] == ':') end--
        if (end - start < 2) return false
        for (i in start until end) {
            if (cell[i] != '-') return false
        }
        return true
    }

    private fun parseInline(input: String, spans: MutableList<StyledSpan>): String {
        if (input.isEmpty()) return ""
        val builder = StringBuilder(input.length)
        var cursor = 0
        while (cursor < input.length) {
            val open = input.indexOf('`', cursor)
            if (open < 0) break
            val close = input.indexOf('`', open + 1)
            if (close < 0) break
            if (close == open + 1) {
                appendProse(input.substring(cursor, open + 1), builder, spans)
                cursor = open + 1
                continue
            }
            if (open > cursor) {
                appendProse(input.substring(cursor, open), builder, spans)
            }
            val start = builder.length
            builder.append(input, open + 1, close)
            spans.add(StyledSpan(InlineStyle.CODE, start, builder.length))
            cursor = close + 1
        }
        if (cursor < input.length) {
            appendProse(input.substring(cursor), builder, spans)
        }
        return builder.toString()
    }

    private fun appendProse(segment: String, output: StringBuilder, outputSpans: MutableList<StyledSpan>) {
        if (segment.isEmpty()) return
        val baseOffset = output.length
        val work = StringBuilder(segment)
        val localSpans = ArrayList<StyledSpan>()

        applyMatches(work, localSpans, InlineStyle.LINK, findLinks(work))
        applyMatches(work, localSpans, InlineStyle.BOLD, findDoubleDelim(work, '*'))
        applyMatches(work, localSpans, InlineStyle.ITALIC, findSingleStar(work))
        applyMatches(work, localSpans, InlineStyle.ITALIC, findSingleUnder(work))
        applyMatches(work, localSpans, InlineStyle.STRIKE, findDoubleDelim(work, '~'))

        output.append(work)
        for (i in localSpans.indices) {
            val span = localSpans[i]
            if (span.end > span.start) {
                span.start += baseOffset
                span.end += baseOffset
                outputSpans.add(span)
            }
        }
    }

    private fun applyMatches(
        work: StringBuilder,
        localSpans: MutableList<StyledSpan>,
        style: InlineStyle,
        matches: ArrayList<MatchRange>,
    ) {
        for (mIdx in matches.size - 1 downTo 0) {
            val m = matches[mIdx]
            val contentLen = m.contentEnd - m.contentStart
            if (contentLen <= 0) continue
            val removedBefore = m.contentStart - m.rawStart
            val removedAfter = m.rawEnd - m.contentEnd
            for (i in localSpans.indices) {
                val existing = localSpans[i]
                val s = shiftIndex(existing.start, m.rawStart, removedBefore, m.contentEnd, removedAfter)
                val e = shiftIndex(existing.end, m.rawStart, removedBefore, m.contentEnd, removedAfter)
                existing.start = s
                existing.end = if (e > s) e else s
            }
            work.delete(m.rawEnd - removedAfter, m.rawEnd)
            work.delete(m.rawStart, m.rawStart + removedBefore)
            localSpans.add(StyledSpan(style, m.rawStart, m.rawStart + contentLen, m.url))
        }
    }

    private fun findLinks(s: CharSequence): ArrayList<MatchRange> {
        val out = ArrayList<MatchRange>()
        var i = 0
        val len = s.length
        while (i < len) {
            val openBracket = indexOfChar(s, '[', i)
            if (openBracket < 0) break
            val closeBracket = indexOfChar(s, ']', openBracket + 1)
            if (closeBracket < 0) break
            if (closeBracket == openBracket + 1 || closeBracket + 1 >= len || s[closeBracket + 1] != '(') {
                i = openBracket + 1
                continue
            }
            val urlStart = closeBracket + 2
            val isHttp = startsWithAt(s, "http://", urlStart) || startsWithAt(s, "https://", urlStart)
            if (!isHttp) {
                i = openBracket + 1
                continue
            }
            val closeParen = indexOfChar(s, ')', urlStart)
            if (closeParen < 0) break
            val url = s.subSequence(urlStart, closeParen).toString()
            out.add(MatchRange(openBracket, closeParen + 1, openBracket + 1, closeBracket, url))
            i = closeParen + 1
        }
        return out
    }

    private fun findDoubleDelim(s: CharSequence, delim: Char): ArrayList<MatchRange> {
        val out = ArrayList<MatchRange>()
        var i = 0
        val len = s.length
        while (i + 3 < len) {
            if (s[i] == delim && s[i + 1] == delim) {
                var j = i + 3 // Content must be at least 1 char (matches .+? lazily).
                var found = -1
                while (j + 1 < len) {
                    if (s[j] == delim && s[j + 1] == delim) {
                        found = j
                        break
                    }
                    j++
                }
                if (found >= 0) {
                    out.add(MatchRange(i, found + 2, i + 2, found))
                    i = found + 2
                    continue
                }
                break
            }
            i++
        }
        return out
    }

    private fun findSingleStar(s: CharSequence): ArrayList<MatchRange> {
        val out = ArrayList<MatchRange>()
        var i = 0
        val len = s.length
        while (i < len) {
            if (s[i] == '*' && (i == 0 || s[i - 1] != '*') && (i + 1 < len && s[i + 1] != '*')) {
                var j = i + 1
                while (j < len && s[j] != '*') j++
                if (j < len && j > i + 1 && (j + 1 >= len || s[j + 1] != '*')) {
                    out.add(MatchRange(i, j + 1, i + 1, j))
                    i = j + 1
                    continue
                }
                i = if (j < len) j + 1 else len
                continue
            }
            i++
        }
        return out
    }

    private fun findSingleUnder(s: CharSequence): ArrayList<MatchRange> {
        val out = ArrayList<MatchRange>()
        var i = 0
        val len = s.length
        while (i < len) {
            if (s[i] == '_' && (i == 0 || !isWordChar(s[i - 1]))) {
                var j = i + 1
                while (j < len && s[j] != '_' && s[j] != '\n') j++
                if (j < len && s[j] == '_' && j > i + 1 && (j + 1 >= len || !isWordChar(s[j + 1]))) {
                    out.add(MatchRange(i, j + 1, i + 1, j))
                    i = j + 1
                    continue
                }
                i = j + 1
                continue
            }
            i++
        }
        return out
    }

    private fun isWordChar(ch: Char): Boolean = ch == '_' || ch.isLetterOrDigit()

    private fun indexOfChar(s: CharSequence, target: Char, start: Int): Int {
        for (i in start until s.length) {
            if (s[i] == target) return i
        }
        return -1
    }

    private fun startsWithAt(s: CharSequence, prefix: String, offset: Int): Boolean {
        if (offset + prefix.length > s.length) return false
        for (i in prefix.indices) {
            if (s[offset + i] != prefix[i]) return false
        }
        return true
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
        val linkError = context.s(S.LINK_OPEN_ERROR)
        val output = SpannableStringBuilder()
        val lines = parsed.lines
        for (index in lines.indices) {
            val line = lines[index]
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
            if (index < lines.lastIndex) output.append('\n')
        }
        return output
    }
}
