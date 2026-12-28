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
    fun supportedNamesAndExternalTempExtensionIncludeEpub() {
        assertTrue(DocumentFiles.isSupportedDocumentName("notes.txt"))
        assertTrue(DocumentFiles.isSupportedDocumentName("README.MD"))
        assertTrue(DocumentFiles.isSupportedDocumentName("novel.EPUB"))
        assertFalse(DocumentFiles.isSupportedDocumentName("book.pdf"))
        assertTrue(DocumentFiles.isEpubName("book.epub"))
        assertFalse(DocumentFiles.isEpubName("book.txt"))

        assertEquals("epub", DocumentFiles.resolveExternalTempExtension("book.EPUB"))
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
    fun moveFileToDirectoryHandlesSameDirAndCollision() {
        val root = Files.createTempDirectory("miniread-shelf").toFile()
        try {
            val shelf = root.resolve(DocumentFiles.BOOKSHELF_DIR_NAME).apply { mkdirs() }
            val doc = root.resolve("story.txt").apply { writeText("hello") }
            val existing = shelf.resolve("story.txt").apply { writeText("older") }
            assertTrue(existing.isFile)

            val moved = DocumentFiles.moveFileToDirectory(doc, shelf)
            assertEquals("story (2).txt", moved.name)
            assertEquals(shelf.canonicalFile, moved.parentFile)
            assertEquals("hello", moved.readText())
            assertFalse(doc.exists())

            val sameDir = DocumentFiles.moveFileToDirectory(moved, shelf)
            assertEquals(moved.canonicalFile, sameDir.canonicalFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sanitizeDocumentBaseNameRejectsEmptyAndPathSeparators() {
        assertEquals("", DocumentFiles.sanitizeDocumentBaseName("   ", "txt"))
        assertEquals("", DocumentFiles.sanitizeDocumentBaseName("..", "txt"))
        assertEquals("chapter_1", DocumentFiles.sanitizeDocumentBaseName("dir/chapter:1", "md"))
    }

    @Test
    fun readingPreferenceMigrationCopiesStaticAndDynamicEpubKeys() {
        val oldBook = "/dir/a.epub"
        val newBook = "/dir/BookShelf/a.epub"
        val store = mutableMapOf<String, Any>(
            ReadingPrefKeys.progress("/dir/a.txt") to 1234L,
            ReadingPrefKeys.scrollRatio("/dir/a.txt") to 0.5f,
            ReadingPrefKeys.viewportRatio("/dir/a.txt") to 0.25f,
            ReadingPrefKeys.jumpByte("/dir/a.txt") to 1300L,
            ReadingPrefKeys.pinnedAt("/dir/a.txt") to 777L,
            ReadingPrefKeys.lastOpened("/dir/a.txt") to 888L,
            ReadingPrefKeys.epubLastChapter(oldBook) to "OEBPS/ch2.xhtml",
            ReadingPrefKeys.epubChapterChar(oldBook, "OEBPS/ch1.xhtml") to 450L,
            ReadingPrefKeys.epubChapterTotal(oldBook, "OEBPS/ch1.xhtml") to 1000L,
            ReadingPrefKeys.epubChapterChar(oldBook, "OEBPS/ch2.xhtml") to 20L,
            ReadingPrefKeys.epubChapterTotal(oldBook, "OEBPS/ch2.xhtml") to 800L,
            // Stale entry on target should be cleared if source lacked a matching key.
            ReadingPrefKeys.epubChapterChar(newBook, "OEBPS/stale.xhtml") to 99L,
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
        assertFalse(ReadingPrefKeys.allFor("/dir/b.txt").contains(ReadingPrefKeys.pinnedAt("/dir/b.txt")))
        assertFalse(ReadingPrefKeys.allFor("/dir/b.txt").contains(ReadingPrefKeys.lastOpened("/dir/b.txt")))

        ReadingPrefKeys.migrate(
            oldPath = oldBook,
            newPath = newBook,
            readValue = { store[it] },
            writeValue = { k, v -> store[k] = v },
            removeKey = { store.remove(it) },
            existingKeys = store.keys,
        )
        assertEquals("OEBPS/ch2.xhtml", store[ReadingPrefKeys.epubLastChapter(newBook)])
        assertEquals(450L, store[ReadingPrefKeys.epubChapterChar(newBook, "OEBPS/ch1.xhtml")])
        assertEquals(1000L, store[ReadingPrefKeys.epubChapterTotal(newBook, "OEBPS/ch1.xhtml")])
        assertEquals(20L, store[ReadingPrefKeys.epubChapterChar(newBook, "OEBPS/ch2.xhtml")])
        assertEquals(800L, store[ReadingPrefKeys.epubChapterTotal(newBook, "OEBPS/ch2.xhtml")])
        assertNull(store[ReadingPrefKeys.epubLastChapter(oldBook)])
        assertNull(store[ReadingPrefKeys.epubChapterChar(oldBook, "OEBPS/ch1.xhtml")])
        assertNull(store[ReadingPrefKeys.epubChapterChar(newBook, "OEBPS/stale.xhtml")])

        val removalKeys = ReadingPrefKeys.keysForRemoval(newBook, store.keys)
        assertTrue(removalKeys.contains(ReadingPrefKeys.epubChapterChar(newBook, "OEBPS/ch1.xhtml")))
        assertTrue(removalKeys.contains(ReadingPrefKeys.epubLastChapter(newBook)))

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
