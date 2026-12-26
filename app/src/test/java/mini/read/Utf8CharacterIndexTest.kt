package mini.read

import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Utf8CharacterIndexTest {
    @Test
    fun emptyFileClampsAllOffsetsToZero() = withDocument(byteArrayOf()) { file ->
        val index = Utf8CharacterIndex.build(file)
        assertEquals(0L, index.totalCharacters)
        assertEquals(0L, index.byteLength)
        for (offset in longArrayOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE)) {
            assertEquals(0L, index.characterAtByte(offset))
            assertEquals(0L, index.byteAtCharacter(offset))
        }
    }

    @Test
    fun asciiFixtureUsesIdenticalByteAndCharacterOffsets() {
        val bytes = "The quick brown fox\r\n0123456789\n".repeat(1500).toByteArray(Charsets.UTF_8)
        withDocument(bytes) { file ->
            val index = Utf8CharacterIndex.build(file)
            val length = bytes.size.toLong()
            assertEquals(length, index.totalCharacters)
            assertEquals(length, index.byteLength)
            for (offset in longArrayOf(0L, 1L, 16_383L, 16_384L, 32_769L, length - 1, length)) {
                assertEquals(offset, index.characterAtByte(offset))
                assertEquals(offset, index.byteAtCharacter(offset))
            }
        }
    }

    @Test
    fun mixedCodePointsCountSupplementaryAndCombiningCharactersIndividually() {
        val content = "A\u00e9\u4e2d\ud83d\ude42e\u0301\r\n"
        assertWidths(content.toByteArray(Charsets.UTF_8), intArrayOf(1, 2, 3, 4, 1, 2, 1, 1))
    }

    @Test
    fun randomLookupsAroundBufferAndCheckpointBoundaries() {
        val prefixLength = 16_383L // First supplementary character crosses the initial buffer edge.
        val repetitions = 10_000
        val content = "a".repeat(prefixLength.toInt()) + "\ud83d\ude42\u4e2dZ\u00e9".repeat(repetitions)
        withDocument(content.toByteArray(Charsets.UTF_8)) { file ->
            val index = Utf8CharacterIndex.build(file)
            assertEquals(prefixLength + 4L * repetitions, index.totalCharacters)
            assertEquals(prefixLength + 10L * repetitions, index.byteLength)
            assertEquals(prefixLength, index.characterAtByte(16_384L))
            val random = Random(7L)
            val boundaries = longArrayOf(0L, 4L, 7L, 8L, 10L)
            repeat(120) { i ->
                val repetition = if (i == 0) 0 else random.nextInt(repetitions)
                val part = i % 4
                val characterOffset = prefixLength + repetition * 4L + part
                val byteOffset = prefixLength + repetition * 10L + boundaries[part]
                assertEquals(byteOffset, index.byteAtCharacter(characterOffset))
                assertEquals(characterOffset, index.characterAtByte(byteOffset))
                val interior = boundaries[part + 1] - boundaries[part] - 1
                assertEquals(characterOffset, index.characterAtByte(byteOffset + interior))
            }
        }
    }

    @Test
    fun malformedPrefixesAndTruncatedTailMatchJavaReplacementWidths() {
        val bytes = intArrayOf(
            0x80, 0xC0, 0xAF, 0x61, // Isolated continuation, overlong leader, continuation, ASCII.
            0xE1, 0x80, 0x62, // An invalid third byte leaves ASCII for the next character.
            0xED, 0xA0, 0x80, // Encoded UTF-16 surrogate is one replacement in OpenJDK.
            0xE0, 0x9F, 0x80, // Overlong 3-byte sequence is three replacements.
            0xF4, 0x90, 0x80, 0x80, // Above U+10FFFF, four replacements.
            0xF0, 0x9F, 0x99, 0x63, // Invalid fourth byte is not consumed.
            0xF0, 0x9F, 0x99, // EOF after a valid prefix is one replacement.
        ).map { it.toByte() }.toByteArray()
        val widths = intArrayOf(1, 1, 1, 1, 2, 1, 3, 1, 1, 1, 1, 1, 1, 1, 3, 1, 3)
        val decoded = String(bytes, Charsets.UTF_8)
        assertEquals(decoded.codePointCount(0, decoded.length), widths.size)
        assertWidths(bytes, widths)
    }

    @Test
    fun randomMalformedDataMatchesJavaCodePointCount() {
        val bytes = ByteArray(75_000).also { Random(17L).nextBytes(it) }
        val decoded = String(bytes, Charsets.UTF_8)
        withDocument(bytes) { file ->
            val index = Utf8CharacterIndex.build(file)
            assertEquals(decoded.codePointCount(0, decoded.length).toLong(), index.totalCharacters)
            assertEquals(bytes.size.toLong(), index.byteAtCharacter(index.totalCharacters))
        }
    }

    @Test
    fun buildHonorsThreadInterruption() = withDocument(byteArrayOf(0x61)) { file ->
        Thread.currentThread().interrupt()
        try {
            Utf8CharacterIndex.build(file)
            fail("Expected an interrupted scan")
        } catch (expected: InterruptedIOException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun lookupFailsCleanlyIfFileLengthChanges() = withDocument("中文测试".repeat(50).toByteArray(Charsets.UTF_8)) { file ->
        val index = Utf8CharacterIndex.build(file)
        file.writeBytes("short".toByteArray(Charsets.UTF_8))
        try {
            index.characterAtByte(100L)
            fail("Expected IOException when file shrank after indexing")
        } catch (_: java.io.IOException) {
            // Expected
        }
        try {
            index.byteAtCharacter(50L)
            fail("Expected IOException when file shrank after indexing")
        } catch (_: java.io.IOException) {
            // Expected
        }
    }

    private fun assertWidths(bytes: ByteArray, widths: IntArray) {
        withDocument(bytes) { file ->
            val index = Utf8CharacterIndex.build(file)
            var boundary = 0L
            assertEquals(bytes.size.toLong(), index.byteLength)
            assertEquals(widths.size.toLong(), index.totalCharacters)
            assertEquals(0L, index.characterAtByte(Long.MIN_VALUE))
            assertEquals(0L, index.byteAtCharacter(Long.MIN_VALUE))
            widths.forEachIndexed { i, width ->
                val character = i.toLong()
                assertEquals(boundary, index.byteAtCharacter(character))
                for (inside in 0 until width) {
                    assertEquals(character, index.characterAtByte(boundary + inside))
                }
                boundary += width
            }
            assertEquals(boundary, index.byteAtCharacter(widths.size.toLong()))
            assertEquals(boundary, index.byteAtCharacter(Long.MAX_VALUE))
            assertEquals(widths.size.toLong(), index.characterAtByte(boundary))
            assertEquals(widths.size.toLong(), index.characterAtByte(Long.MAX_VALUE))
        }
    }

    private fun withDocument(bytes: ByteArray, body: (File) -> Unit) {
        val file = Files.createTempFile("mini-read-utf8", ".txt").toFile()
        try {
            file.writeBytes(bytes)
            body(file)
        } finally {
            file.delete()
        }
    }
}
