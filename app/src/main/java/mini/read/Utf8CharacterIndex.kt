package mini.read

import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** Maps byte boundaries to Unicode code-point counts for an unchanged UTF-8 file. */
internal class Utf8CharacterIndex private constructor(
    private val file: File,
    val totalCharacters: Long,
    val byteLength: Long,
    private val checkpointBytes: LongArray,
    private val checkpointCharacters: LongArray,
    private val checkpointCount: Int,
) {
    /** Counts complete decoded characters before [byteOffset], clamped to the file bounds. */
    fun characterAtByte(byteOffset: Long): Long {
        val target = byteOffset.coerceIn(0L, byteLength)
        if (target == 0L || totalCharacters == byteLength) return target
        if (target == byteLength) return totalCharacters

        val checkpoint = floorCheckpoint(checkpointBytes, target)
        val start = checkpointBytes[checkpoint]
        var characters = checkpointCharacters[checkpoint]
        if (target == start) return characters

        return RandomAccessFile(file, "r").use { input ->
            if (input.length() != byteLength) throw java.io.IOException("File length changed while reading index")
            val scanner = Scanner(input, start, byteLength)
            while (scanner.position < target) {
                scanner.advance()
                if (scanner.position > target) break // Inside a code point or replacement.
                characters++
            }
            characters
        }
    }

    /** Returns the exact byte boundary after [characterOffset] decoded characters (clamped). */
    fun byteAtCharacter(characterOffset: Long): Long {
        val target = characterOffset.coerceIn(0L, totalCharacters)
        if (target == 0L || totalCharacters == byteLength) return target
        if (target == totalCharacters) return byteLength

        val checkpoint = floorCheckpoint(checkpointCharacters, target)
        val start = checkpointBytes[checkpoint]
        var remaining = target - checkpointCharacters[checkpoint]
        if (remaining == 0L) return start

        return RandomAccessFile(file, "r").use { input ->
            if (input.length() != byteLength) throw java.io.IOException("File length changed while reading index")
            val scanner = Scanner(input, start, byteLength)
            while (remaining > 0) {
                scanner.advance()
                remaining--
            }
            scanner.position
        }
    }

    private fun floorCheckpoint(positions: LongArray, target: Long): Int {
        val found = positions.binarySearch(target, toIndex = checkpointCount)
        return if (found >= 0) found else -found - 2
    }

    companion object {
        private const val BLOCK_BYTES = 16 * 1024
        private const val MAX_CHECKPOINTS = 16 * 1024

        /** Streams the file once. Throws [InterruptedIOException] if interrupted during the scan. */
        fun build(file: File): Utf8CharacterIndex = RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            // Widen the spacing for very large files to cap checkpoint memory at 256 KiB.
            val lastByte = (length - 1).coerceAtLeast(0L)
            val stride = maxOf(BLOCK_BYTES.toLong(), lastByte / MAX_CHECKPOINTS + 1)
            val capacity = (lastByte / stride + 1).toInt()
            val bytes = LongArray(capacity)
            val characters = LongArray(capacity)
            var checkpoints = 1 // The first checkpoint is (0 bytes, 0 characters).
            var count = 0L
            val scanner = Scanner(input, 0L, length)
            while (scanner.position < length) {
                scanner.advance()
                count++
                val position = scanner.position
                if (position < length && position - bytes[checkpoints - 1] >= stride) {
                    bytes[checkpoints] = position
                    characters[checkpoints] = count
                    checkpoints++
                }
            }
            checkInterrupted()
            Utf8CharacterIndex(file, count, length, bytes, characters, checkpoints)
        }

        private fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("UTF-8 index scan interrupted")
        }
    }

    private class Scanner(private val input: RandomAccessFile, start: Long, private val end: Long) {
        private val buffer = ByteArray(BLOCK_BYTES + 3)
        private var cursor = 0
        private var filled = 0
        var position = start
            private set

        init {
            checkInterrupted()
            input.seek(start)
        }

        fun advance() {
            if (cursor == filled) refill()
            val first = byteAt(0)
            val width = if (first < 0x80) 1 else multibyteWidth(first)
            cursor += width
            position += width
        }

        // A malformed prefix counts as one replacement, with OpenJDK's UTF-8 error boundaries.
        private fun multibyteWidth(first: Int): Int {
            val expected = when (first) {
                in 0xC2..0xDF -> 2
                in 0xE0..0xEF -> 3
                in 0xF0..0xF4 -> 4
                else -> return 1
            }
            if (filled - cursor < expected && end - position > filled - cursor) refill()
            val second = byteAt(1)
            if (second !in 0x80..0xBF ||
                (first == 0xE0 && second < 0xA0) ||
                (first == 0xF0 && second < 0x90) ||
                (first == 0xF4 && second > 0x8F)
            ) return 1
            if (expected == 2 || byteAt(2) !in 0x80..0xBF) return 2
            // OpenJDK replaces an encoded UTF-16 surrogate with one replacement for all 3 bytes.
            if (expected == 3 || byteAt(3) !in 0x80..0xBF) return 3
            return 4
        }

        private fun byteAt(offset: Int): Int =
            if (offset < filled - cursor) buffer[cursor + offset].toInt() and 0xFF else -1

        private fun refill() {
            checkInterrupted()
            val unread = filled - cursor
            if (unread > 0) System.arraycopy(buffer, cursor, buffer, 0, unread)
            val count = minOf(BLOCK_BYTES.toLong(), end - position - unread).toInt()
            input.readFully(buffer, unread, count)
            cursor = 0
            filled = unread + count
        }
    }
}
