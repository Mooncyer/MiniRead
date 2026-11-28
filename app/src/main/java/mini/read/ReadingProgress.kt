package mini.read

import kotlin.math.roundToInt
import kotlin.math.roundToLong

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
