package mini.read

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubParserTest {
    private fun writeZip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(file)).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private fun text(value: String): ByteArray = value.toByteArray(StandardCharsets.UTF_8)

    @Test
    fun parsesEpub3NavMetadataAndChapterLinksAndImages() {
        val dir = Files.createTempDirectory("miniread-epub3").toFile()
        try {
            val epub = dir.resolve("sample.epub")
            val imageBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            writeZip(
                epub,
                mapOf(
                    "mimetype" to text("application/epub+zip"),
                    "META-INF/container.xml" to text(
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                          <rootfiles>
                            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                          </rootfiles>
                        </container>
                        """.trimIndent(),
                    ),
                    "OEBPS/content.opf" to text(
                        """
                        <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                            <dc:title>手表阅读测试</dc:title>
                            <dc:creator>MiniRead</dc:creator>
                          </metadata>
                          <manifest>
                            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                            <item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/>
                            <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                            <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                            <item id="pic" href="images/fig1.png" media-type="image/png"/>
                          </manifest>
                          <spine>
                            <itemref idref="cover"/>
                            <itemref idref="ch1"/>
                            <itemref idref="ch2"/>
                          </spine>
                        </package>
                        """.trimIndent(),
                    ),
                    "OEBPS/nav.xhtml" to text(
                        """
                        <html><body>
                          <nav epub:type="toc">
                            <ol>
                              <li><a href="text/ch1.xhtml">第一章 开始</a></li>
                              <li><a href="text/ch2.xhtml">第二章 深入</a></li>
                            </ol>
                          </nav>
                        </body></html>
                        """.trimIndent(),
                    ),
                    "OEBPS/cover.xhtml" to text(
                        """
                        <html><body>
                          <svg viewBox="0 0 100 100"><image xlink:href="images/fig1.png"/></svg>
                        </body></html>
                        """.trimIndent(),
                    ),
                    "OEBPS/text/ch1.xhtml" to text(
                        """
                        <!DOCTYPE html [ <!ENTITY fake "boom"> ]>
                        <html><head><title>Ignored Head</title><style>.a{color:red}</style></head>
                        <body>
                          <h1>Title&nbsp;&mdash;&nbsp;&#x4E2D;</h1>
                          <p>Read <b>bold</b> and <ruby>漢<rp>(</rp><rt>かん</rt><rp>)</rp></ruby> &ldquo;quote&rdquo;<br>next line</p>
                          <img src="../images/fig1.png" alt="Figure 1">
                          <p>Go to <a href="ch2.xhtml#sec1">next</a> or <a href="https://example.com">site</a></p>
                        </body></html>
                        """.trimIndent(),
                    ),
                    "OEBPS/text/ch2.xhtml" to text("<html><body><p>Chapter two 😀 end</p></body></html>"),
                    "OEBPS/images/fig1.png" to imageBytes,
                ),
            )

            val book = EpubParser.parseMetadata(epub)
            assertEquals("手表阅读测试", book.title)
            assertEquals("MiniRead", book.author)
            assertEquals(3, book.chapters.size)
            assertEquals("OEBPS/cover.xhtml", book.chapters[0].href)
            assertEquals("第一章 开始", book.chapters[1].title)
            assertEquals("第二章 深入", book.chapters[2].title)

            val cover = EpubChapterParser.parseChapter(epub, "OEBPS/cover.xhtml")
            assertTrue(cover.chunks[0].text.contains("[Cover image]"))
            assertEquals("OEBPS/images/fig1.png", cover.chunks[0].spans.first { it.type == EpubSpanType.IMAGE }.target)

            val ch1 = EpubChapterParser.parseChapter(epub, "OEBPS/text/ch1.xhtml")
            val fullText = ch1.chunks.joinToString("") { it.text }
            assertTrue(fullText.contains("Title\u00A0—\u00A0中"))
            assertTrue(fullText.contains("Read bold and 漢 “quote”\nnext line"))
            assertTrue(!fullText.contains("Ignored Head"))
            assertTrue(!fullText.contains("かん"))
            assertTrue(fullText.contains("[Illustration: Figure 1]"))
            val spans = ch1.chunks.flatMap { it.spans }
            assertEquals("OEBPS/images/fig1.png", spans.first { it.type == EpubSpanType.IMAGE }.target)
            assertEquals("OEBPS/text/ch2.xhtml", spans.first { it.type == EpubSpanType.INTERNAL_LINK }.target)
            assertEquals("https://example.com", spans.first { it.type == EpubSpanType.EXTERNAL_LINK }.target)

            val ch2 = EpubChapterParser.parseChapter(epub, "OEBPS/text/ch2.xhtml")
            assertEquals("Chapter two 😀 end".codePointCount(0, "Chapter two 😀 end".length).toLong(), ch2.totalCharacters)
            assertEquals(0, ch2.chunkIndexForCharacter(ch2.totalCharacters))

            val imgCache = dir.resolve("cache")
            val extracted = EpubZip.extractImage(epub, "OEBPS/images/fig1.png", imgCache)
            assertTrue(extracted != null && extracted.isFile)
            assertEquals(imageBytes.toList(), extracted!!.readBytes().toList())
            assertNull(EpubZip.extractImage(epub, "../../etc/passwd", imgCache))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesEpub2NcxAndHandlesFallbackTitleAndFontObfuscation() {
        val dir = Files.createTempDirectory("miniread-epub2").toFile()
        try {
            val epub = dir.resolve("legacy.epub")
            writeZip(
                epub,
                mapOf(
                    "META-INF/container.xml" to text(
                        """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
                    ),
                    "META-INF/encryption.xml" to text(
                        """
                        <encryption>
                          <EncryptedData>
                            <EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
                            <CipherData><CipherReference URI="fonts/a.otf"/></CipherData>
                          </EncryptedData>
                        </encryption>
                        """.trimIndent(),
                    ),
                    "content.opf" to text(
                        """
                        <package>
                          <metadata><dc:title>Legacy Book</dc:title></metadata>
                          <manifest>
                            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                            <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                            <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
                          </manifest>
                          <spine toc="ncx">
                            <itemref idref="c1"/>
                            <itemref idref="c2"/>
                          </spine>
                        </package>
                        """.trimIndent(),
                    ),
                    "toc.ncx" to text(
                        """
                        <ncx><navMap>
                          <navPoint id="p1"><navLabel><text>Intro</text></navLabel><content src="c1.xhtml"/></navPoint>
                        </navMap></ncx>
                        """.trimIndent(),
                    ),
                    "c1.xhtml" to text("<html><body><p>Hello</p></body></html>"),
                    "c2.xhtml" to text("<html><body><h2>Fallback Heading</h2><p>World</p></body></html>"),
                ),
            )

            val book = EpubParser.parseMetadata(epub)
            assertEquals("Legacy Book", book.title)
            assertEquals(listOf("Intro", "Fallback Heading"), book.chapters.map { it.title })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = EpubDrmException::class)
    fun rejectsDrmProtectedEpub() {
        val dir = Files.createTempDirectory("miniread-epub-drm").toFile()
        try {
            val epub = dir.resolve("drm.epub")
            writeZip(
                epub,
                mapOf(
                    "META-INF/rights.xml" to text("<rights/>"),
                    "META-INF/container.xml" to text("<container><rootfiles><rootfile full-path=\"c.opf\"/></rootfiles></container>"),
                ),
            )
            EpubParser.parseMetadata(epub)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversalAndPreservesPlusInPercentDecoding() {
        assertNull(EpubZip.normalizeZipPath("../../secret.txt"))
        assertNull(EpubZip.resolveRelative("OEBPS/text/ch1.xhtml", "../../../etc/passwd"))
        assertEquals("OEBPS/images/a+b c.png", EpubZip.resolveRelative("OEBPS/text/ch1.xhtml", "../images/a+b%20c.png"))
    }
}
