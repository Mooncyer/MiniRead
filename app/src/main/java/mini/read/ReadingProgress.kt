package mini.read

import java.io.InterruptedIOException
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Maps UTF-16 offsets to Unicode code-point counts for an immutable in-memory editor snapshot. */
internal class TextCharacterIndex private constructor(
    private val text: String,
    val totalCharacters: Long,
    private val checkpointOffsets: IntArray,
    private val checkpointCharacters: LongArray,
    private val checkpointCount: Int,
) {
    /** Counts complete decoded code points before [utf16Offset], clamped to text bounds. */
    fun characterAtOffset(utf16Offset: Int): Long {
        val target = utf16Offset.coerceIn(0, text.length)
        if (target == 0 || totalCharacters == text.length.toLong()) return target.toLong()
        if (target == text.length) return totalCharacters

        val checkpoint = floorCheckpoint(checkpointOffsets, target)
        var offset = checkpointOffsets[checkpoint]
        var characters = checkpointCharacters[checkpoint]
        while (offset < target) {
            val width = Character.charCount(text.codePointAt(offset))
            if (offset + width > target) break // Inside a surrogate pair.
            offset += width
            characters++
        }
        return characters
    }

    /** Returns the UTF-16 offset after [characterOffset] code points, clamped to text bounds. */
    fun offsetAtCharacter(characterOffset: Long): Int {
        val target = characterOffset.coerceIn(0L, totalCharacters)
        if (target == 0L || totalCharacters == text.length.toLong()) return target.toInt()
        if (target == totalCharacters) return text.length

        val checkpoint = floorCheckpoint(checkpointCharacters, target)
        var offset = checkpointOffsets[checkpoint]
        var remaining = target - checkpointCharacters[checkpoint]
        while (remaining > 0L && offset < text.length) {
            offset += Character.charCount(text.codePointAt(offset))
            remaining--
        }
        return offset
    }

    private fun floorCheckpoint(positions: IntArray, target: Int): Int {
        val found = positions.binarySearch(target, toIndex = checkpointCount)
        return if (found >= 0) found else -found - 2
    }

    private fun floorCheckpoint(positions: LongArray, target: Long): Int {
        val found = positions.binarySearch(target, toIndex = checkpointCount)
        return if (found >= 0) found else -found - 2
    }

    companion object {
        private const val CHECKPOINT_STRIDE = 16 * 1024

        /** Scans [text] once. Throws [InterruptedIOException] if interrupted during the scan. */
        fun build(text: String): TextCharacterIndex {
            val length = text.length
            val capacity = (length / CHECKPOINT_STRIDE + 1).coerceAtLeast(1)
            val offsets = IntArray(capacity)
            val characters = LongArray(capacity)
            var checkpoints = 1
            var offset = 0
            var count = 0L
            while (offset < length) {
                if ((count and 0x3FFFL) == 0L && Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Editor character index scan interrupted")
                }
                offset += Character.charCount(text.codePointAt(offset))
                count++
                if (offset < length && offset - offsets[checkpoints - 1] >= CHECKPOINT_STRIDE) {
                    offsets[checkpoints] = offset
                    characters[checkpoints] = count
                    checkpoints++
                }
            }
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Editor character index scan interrupted")
            }
            return TextCharacterIndex(text, count, offsets, characters, checkpoints)
        }
    }
}

internal object ReadingProgress {
    const val MIN_CHARACTERS = 10_000L

    fun percent(position: Long, total: Long): Int = when {
        total <= 0L || position <= 0L -> 0
        position >= total -> 100
        else -> (position.toDouble() / total * 100).roundToInt().coerceIn(0, 99)
    }

    fun character(percent: Int, total: Long): Long = when {
        percent <= 0 -> 0L
        percent >= 100 -> total
        else -> (total * (percent / 100.0)).roundToLong()
    }

    /** Four crown units are one percentage point at the default sensitivity of four. */
    class Crown {
        private var remainder = 0.0

        fun step(axis: Float, sensitivity: Int, percent: Int): Int {
            val delta = -axis.toDouble() * sensitivity.coerceIn(1, 8) / 16.0
            if (!delta.isFinite()) return percent
            val exact = remainder + delta.coerceIn(-100.0, 100.0)
            val movement = exact.roundToInt()
            val next = (percent + movement).coerceIn(0, 100)
            remainder = if ((next == 0 && delta < 0) || (next == 100 && delta > 0)) 0.0 else exact - movement
            return next
        }
    }
}

/** Markdown changes visible text but preserves source newlines; align matching source lines. */
internal fun matchingLineOffset(from: CharSequence, to: CharSequence, offset: Int): Int {
    if (offset <= 0) return 0
    if (offset >= from.length) return to.length
    var fromStart = 0
    var toStart = 0
    while (true) {
        val fromEnd = from.indexOf('\n', fromStart).let { if (it < 0) from.length else it }
        val toEnd = to.indexOf('\n', toStart).let { if (it < 0) to.length else it }
        if (offset <= fromEnd || fromEnd == from.length) {
            val width = fromEnd - fromStart
            val relative = if (width == 0) 0 else ((offset - fromStart).toDouble() / width * (toEnd - toStart)).roundToInt()
            return (toStart + relative).coerceIn(toStart, toEnd)
        }
        fromStart = fromEnd + 1
        toStart = (toEnd + 1).coerceAtMost(to.length)
    }
}

internal fun CharSequence.codePointBoundary(offset: Int): Int {
    val at = offset.coerceIn(0, length)
    return if (at in 1 until length && Character.isLowSurrogate(this[at]) &&
        Character.isHighSurrogate(this[at - 1])) at - 1 else at
}
