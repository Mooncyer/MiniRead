package mini.read

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import kotlin.math.min

internal data class Page(
    val start: Long,
    val nextStart: Long,
    val text: String,
    val startFence: String? = null,
    val endFence: String? = null,
)

/** Bounded UTF-8 page reader. Reuses a single [RandomAccessFile] per operation. */
internal class FilePageReader(private val file: File) {
    companion object {
        private const val WINDOW_BYTES = 12 * 1024
        private const val MAX_UTF8_CHAR_BYTES = 4
    }

    fun length(): Long = file.length()

    fun readPage(startOffset: Long, trackMarkdownFence: Boolean = false): Page {
        synchronized(file) {
            val size = file.length()
            if (size == 0L) return Page(0L, 0L, "")
            RandomAccessFile(file, "r").use { raf ->
                val normalized = normalizeStart(raf, startOffset, size)
                val startFence = if (trackMarkdownFence && normalized > 0L) {
                    fenceStateBefore(raf, normalized)
                } else null
                return readPageInternal(raf, normalized, size, startFence, trackMarkdownFence)
            }
        }
    }

    /** Reads [startOffset] using a known preceding markdown fence state (avoids rescanning). */
    fun readPageWithFence(startOffset: Long, startFence: String?): Page {
        synchronized(file) {
            val size = file.length()
            if (size == 0L) return Page(0L, 0L, "", startFence, startFence)
            RandomAccessFile(file, "r").use { raf ->
                val normalized = normalizeStart(raf, startOffset, size)
                return readPageInternal(raf, normalized, size, startFence, trackMarkdownFence = true)
            }
        }
    }

    /** UTF-16 offset for a known UTF-8 character boundary within the selected page. */
    fun sourceOffset(pageStart: Long, byteOffset: Long): Int {
        synchronized(file) {
            val size = file.length()
            if (byteOffset <= pageStart || pageStart < 0L || pageStart >= size) return 0
            val count = (byteOffset - pageStart)
                .coerceAtMost(WINDOW_BYTES.toLong())
                .coerceAtMost(size - pageStart)
                .toInt()
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(pageStart)
                val read = readUpTo(raf, bytes, count)
                if (read <= 0) return 0
                return String(bytes, 0, read, StandardCharsets.UTF_8).length
            }
        }
    }

    /** Returns page starts through the page containing [offset], including that page. */
    fun pageStartsUntil(offset: Long): List<Long> {
        synchronized(file) {
            val size = file.length()
            if (size == 0L) return listOf(0L)
            val target = offset.coerceIn(0L, size)
            val starts = ArrayList<Long>()
            RandomAccessFile(file, "r").use { raf ->
                var cursor = 0L
                while (true) {
                    starts.add(cursor)
                    if (cursor >= target || cursor >= size) return starts
                    val page = readPageInternal(raf, cursor, size, startFence = null, trackMarkdownFence = false)
                    if (page.nextStart <= cursor) return starts
                    cursor = page.nextStart
                    if (cursor > target) return starts
                }
            }
        }
    }

    /** Scans line starts from byte 0 to [offset] to recover active fenced code block state. */
    fun markdownFenceBefore(offset: Long): String? {
        synchronized(file) {
            val size = file.length()
            if (offset <= 0L || size == 0L) return null
            RandomAccessFile(file, "r").use { raf ->
                return fenceStateBefore(raf, offset.coerceAtMost(size))
            }
        }
    }

    private fun fenceStateBefore(raf: RandomAccessFile, endOffset: Long): String? {
        raf.seek(0L)
        val buffer = ByteArray(WINDOW_BYTES)
        val lineBytes = java.io.ByteArrayOutputStream(128)
        var remaining = endOffset
        var activeFence: String? = null
        while (remaining > 0L) {
            val toRead = min(buffer.size.toLong(), remaining).toInt()
            val count = readUpTo(raf, buffer, toRead)
            if (count <= 0) break
            var start = 0
            for (i in 0 until count) {
                if (buffer[i].toInt() == 10) {
                    val line = if (lineBytes.size() == 0) {
                        String(buffer, start, i - start, StandardCharsets.UTF_8)
                    } else {
                        lineBytes.write(buffer, start, i - start)
                        val combined = lineBytes.toString(StandardCharsets.UTF_8.name())
                        lineBytes.reset()
                        combined
                    }
                    activeFence = stepFence(activeFence, line)
                    start = i + 1
                }
            }
            if (start < count && lineBytes.size() < 4096) {
                lineBytes.write(buffer, start, count - start)
            }
            remaining -= count
        }
        return activeFence
    }

    private fun stepFence(activeFence: String?, rawLine: String): String? {
        val line = rawLine.trimEnd('\r')
        val token = MarkdownParser.fenceToken(line) ?: return activeFence
        return when {
            activeFence == null -> token
            activeFence == token && line.trimStart().removePrefix(token).isBlank() -> null
            else -> activeFence
        }
    }

    private fun readPageInternal(
        raf: RandomAccessFile,
        start: Long,
        size: Long,
        startFence: String?,
        trackMarkdownFence: Boolean,
    ): Page {
        if (size == 0L || start >= size) return Page(start, size, "", startFence, startFence)
        raf.seek(start)
        val available = min(WINDOW_BYTES.toLong(), size - start).toInt()
        val bytes = ByteArray(available)
        val count = readUpTo(raf, bytes, available)
        if (count <= 0) return Page(start, size, "", startFence, startFence)
        var end = utf8SafeLength(bytes, count).coerceIn(1, count)
        if (start + end < size) {
            var newline = end - 1
            val lowerBound = (end / 2).coerceAtLeast(1)
            while (newline >= lowerBound && bytes[newline].toInt() != 10) newline--
            if (newline >= lowerBound) end = newline + 1
        }
        val next = (start + end).coerceAtMost(size)
        val text = String(bytes, 0, end, StandardCharsets.UTF_8)
        val endFence = if (trackMarkdownFence) MarkdownParser.updateFenceState(text, startFence) else null
        return Page(start, if (next > start) next else size, text, startFence, endFence)
    }

    private fun readUpTo(raf: RandomAccessFile, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = raf.read(buffer, total, length - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun normalizeStart(raf: RandomAccessFile, offset: Long, size: Long): Long {
        val initial = offset.coerceIn(0L, size)
        if (initial == 0L || initial == size) return initial
        var start = initial
        var backed = 0
        while (start > 0L && backed < MAX_UTF8_CHAR_BYTES - 1) {
            raf.seek(start)
            val current = raf.read()
            if (current < 0 || current and 0xC0 != 0x80) return start
            start--
            backed++
        }
        // Check whether we landed on a valid UTF-8 lead byte within 3 bytes back.
        if (start >= 0L) {
            raf.seek(start)
            val lead = raf.read()
            if (lead >= 0 && lead and 0xC0 != 0x80) {
                val width = utf8Width(lead)
                if (width > backed) return start
            }
        }
        // Malformed continuation run (e.g., GBK/binary): do not walk back to byte 0.
        return initial
    }

    private fun utf8SafeLength(bytes: ByteArray, count: Int): Int {
        if (count <= 0) return 0
        val last = bytes[count - 1].toInt() and 0xFF
        if (last and 0x80 == 0) return count
        if (last and 0xC0 != 0x80) return if (count > 1) count - 1 else count
        var lead = count - 1
        var continuations = 0
        while (lead >= 0 && (bytes[lead].toInt() and 0xC0) == 0x80) {
            continuations++
            if (continuations >= MAX_UTF8_CHAR_BYTES) {
                // Four+ consecutive continuation bytes cannot belong to a valid UTF-8 code point.
                return count
            }
            lead--
        }
        if (lead < 0) return count
        val leadByte = bytes[lead].toInt() and 0xFF
        val width = utf8Width(leadByte)
        return if (width <= 1 || lead + width <= count || lead == 0) count else lead
    }

    private fun utf8Width(leadByte: Int): Int = when {
        leadByte in 0xC2..0xDF -> 2
        leadByte in 0xE0..0xEF -> 3
        leadByte in 0xF0..0xF4 -> 4
        else -> 1
    }
}
