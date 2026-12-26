package mini.read

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentFilesTest {
    @Test
    fun sanitizeFileNameBlocksTraversalControlCharsAndHiddenDots() {
        assertEquals("evil.txt", DocumentFiles.sanitizeFileName("../../evil.txt"))
        assertEquals("secret.md", DocumentFiles.sanitizeFileName("..\\..\\secret.md"))
        assertEquals("note_bad_name.txt", DocumentFiles.sanitizeFileName("note:bad\nname.txt"))
        assertEquals("hidden.txt", DocumentFiles.sanitizeFileName("...hidden.txt"))
        assertEquals("document.txt", DocumentFiles.sanitizeFileName(".."))
        assertEquals("document.txt", DocumentFiles.sanitizeFileName("   "))
        assertEquals("document.txt", DocumentFiles.sanitizeFileName("."))
    }

    @Test
    fun sanitizeFileNameTruncatesLongMultibyteNamesPreservingExtension() {
        val raw = "中".repeat(120) + ".md"
        val result = DocumentFiles.sanitizeFileName(raw)
        assertTrue(result.endsWith(".md"))
        assertTrue(result.toByteArray(Charsets.UTF_8).size <= 200)
    }

    @Test
    fun externalTempExtensionPreservesMarkdown() {
        assertEquals("md", DocumentFiles.resolveExternalTempExtension("README.MD"))
        assertEquals("md", DocumentFiles.resolveExternalTempExtension("notes.md"))
        assertEquals("txt", DocumentFiles.resolveExternalTempExtension("book.txt"))
        assertEquals("txt", DocumentFiles.resolveExternalTempExtension(null))
    }

    @Test
    fun uniqueFileAndAtomicCreateAvoidCollisionsAndKeepExtensionStyle() {
        val dir = Files.createTempDirectory("miniread-doc-files").toFile()
        try {
            val first = DocumentFiles.createUniqueFile(dir, "book.txt")
            val second = DocumentFiles.createUniqueFile(dir, "book.txt")
            assertEquals("book.txt", first.name)
            assertEquals("book (2).txt", second.name)
            assertTrue(first.isFile && second.isFile)

            val noExt1 = DocumentFiles.createUniqueFile(dir, "README")
            val noExt2 = DocumentFiles.createUniqueFile(dir, "README")
            assertEquals("README", noExt1.name)
            assertEquals("README (2)", noExt2.name)

            val traversed = DocumentFiles.safeChildFile(dir, "../../outside.txt")
            assertEquals(dir.canonicalFile, traversed.parentFile)
            assertEquals("outside.txt", traversed.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sanitizeDocumentBaseNameRejectsEmptyAndPathSeparators() {
        assertEquals("", DocumentFiles.sanitizeDocumentBaseName("   ", "txt"))
        assertEquals("", DocumentFiles.sanitizeDocumentBaseName("..", "txt"))
        assertEquals("chapter_1", DocumentFiles.sanitizeDocumentBaseName("dir/chapter:1", "md"))
    }

    @Test
    fun readingPreferenceMigrationCopiesAllKeysAndRemovesOldKeys() {
        val store = mutableMapOf<String, Any>(
            ReadingPrefKeys.progress("/dir/a.txt") to 1234L,
            ReadingPrefKeys.scrollRatio("/dir/a.txt") to 0.5f,
            ReadingPrefKeys.viewportRatio("/dir/a.txt") to 0.25f,
            ReadingPrefKeys.jumpByte("/dir/a.txt") to 1300L,
            ReadingPrefKeys.pinnedAt("/dir/a.txt") to 777L,
            ReadingPrefKeys.lastOpened("/dir/a.txt") to 888L,
            // Stale entry on target should be cleared if source lacked a key.
            ReadingPrefKeys.jumpByte("/dir/c.txt") to 999L,
            ReadingPrefKeys.pinnedAt("/dir/c.txt") to 555L,
            ReadingPrefKeys.progress("/dir/c.txt") to 100L,
        )
        ReadingPrefKeys.migrate(
            oldPath = "/dir/a.txt",
            newPath = "/dir/b.txt",
            readValue = { store[it] },
            writeValue = { k, v -> store[k] = v },
            removeKey = { store.remove(it) },
        )
        assertEquals(1234L, store[ReadingPrefKeys.progress("/dir/b.txt")])
        assertEquals(0.5f, store[ReadingPrefKeys.scrollRatio("/dir/b.txt")])
        assertEquals(0.25f, store[ReadingPrefKeys.viewportRatio("/dir/b.txt")])
        assertEquals(1300L, store[ReadingPrefKeys.jumpByte("/dir/b.txt")])
        assertEquals(777L, store[ReadingPrefKeys.pinnedAt("/dir/b.txt")])
        assertEquals(888L, store[ReadingPrefKeys.lastOpened("/dir/b.txt")])
        for (oldKey in ReadingPrefKeys.allDocumentKeysFor("/dir/a.txt")) {
            assertNull(store[oldKey])
        }
        // Edit progress reset list must never include pin or last-opened metadata.
        assertFalse(ReadingPrefKeys.allFor("/dir/b.txt").contains(ReadingPrefKeys.pinnedAt("/dir/b.txt")))
        assertFalse(ReadingPrefKeys.allFor("/dir/b.txt").contains(ReadingPrefKeys.lastOpened("/dir/b.txt")))

        // Source with only progress key clears stale jump-byte and pinned-at on destination.
        store[ReadingPrefKeys.progress("/dir/d.txt")] = 42L
        ReadingPrefKeys.migrate(
            oldPath = "/dir/d.txt",
            newPath = "/dir/c.txt",
            readValue = { store[it] },
            writeValue = { k, v -> store[k] = v },
            removeKey = { store.remove(it) },
        )
        assertEquals(42L, store[ReadingPrefKeys.progress("/dir/c.txt")])
        assertFalse(store.containsKey(ReadingPrefKeys.jumpByte("/dir/c.txt")))
        assertFalse(store.containsKey(ReadingPrefKeys.pinnedAt("/dir/c.txt")))
        assertFalse(store.containsKey(ReadingPrefKeys.progress("/dir/d.txt")))
    }
}
