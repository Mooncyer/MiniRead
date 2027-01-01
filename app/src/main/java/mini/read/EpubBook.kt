package mini.read

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal class EpubDrmException(message: String) : IOException(message)
internal class EpubTooLargeException(message: String) : IOException(message)

internal class EpubChapter(
    val index: Int,
    val title: String,
    val href: String,
    val mediaType: String,
)

internal class EpubBook(
    var file: File,
    val title: String,
    val author: String?,
    val chapters: List<EpubChapter>,
)

internal enum class EpubSpanType {
    HEADING_LARGE,
    HEADING_SMALL,
    BOLD,
    ITALIC,
    STRIKE,
    CODE,
    QUOTE,
    EXTERNAL_LINK,
    INTERNAL_LINK,
    IMAGE,
}

internal class EpubSpan(
    val type: EpubSpanType,
    val start: Int,
    val end: Int,
    val target: String = "",
)

internal class EpubChunk(
    val startChar: Long,
    val charCount: Long,
    val text: String,
    val spans: List<EpubSpan>,
)

internal class EpubChapterContent(
    val chunks: List<EpubChunk>,
    val totalCharacters: Long,
) {
    fun chunkIndexForCharacter(charOffset: Long): Int {
        if (chunks.isEmpty()) return 0
        val target = charOffset.coerceIn(0L, totalCharacters)
        var low = 0
        var high = chunks.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val chunk = chunks[mid]
            val end = chunk.startChar + chunk.charCount
            when {
                target < chunk.startChar -> high = mid - 1
                target >= end && mid < chunks.lastIndex -> low = mid + 1
                else -> return mid
            }
        }
        return chunks.lastIndex
    }
}

internal object EpubZip {
    const val MAX_XML_BYTES = 4 * 1024 * 1024
    const val MAX_IMAGE_BYTES = 64 * 1024 * 1024
    private fun isFontObfuscationAlgo(algo: String): Boolean =
        algo == "http://www.idpf.org/2008/embedding" || algo == "http://ns.adobe.com/pdf/enc#RC"

    fun normalizeZipPath(raw: String): String? {
        val noFragment = raw.substringBefore('#').substringBefore('?').trim()
        if (noFragment.isEmpty()) return null
        val decoded = decodePercentUtf8(noFragment).replace('\\', '/')
        val parts = ArrayList<String>()
        for (segment in decoded.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> {
                    if (parts.isEmpty()) return null
                    parts.removeAt(parts.lastIndex)
                }
                segment.indexOf('\u0000') >= 0 -> return null
                else -> parts.add(segment)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    fun resolveRelative(baseFile: String, href: String): String? {
        val clean = href.substringBefore('#').substringBefore('?').trim()
        if (clean.isEmpty()) return null
        if (clean.startsWith('/')) return normalizeZipPath(clean.trimStart('/'))
        val baseDir = baseFile.substringBeforeLast('/', "")
        val combined = if (baseDir.isEmpty()) clean else "$baseDir/$clean"
        return normalizeZipPath(combined)
    }

    fun decodePercentUtf8(value: String): String {
        if (value.indexOf('%') < 0) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = hexDigit(value[i + 1])
                val lo = hexDigit(value[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    fun findEntry(zip: ZipFile, path: String): ZipEntry? {
        val normalized = normalizeZipPath(path) ?: return null
        zip.getEntry(normalized)?.let { return it }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.name.equals(normalized, ignoreCase = true)) return entry
        }
        return null
    }

    fun readTextBounded(zip: ZipFile, entry: ZipEntry, maxBytes: Int = MAX_XML_BYTES): String {
        val bytes = zip.getInputStream(entry).use { readBytesBounded(it, maxBytes) }
        val text = String(bytes, StandardCharsets.UTF_8)
        return if (text.startsWith('\uFEFF')) text.substring(1) else text
    }

    fun readBytesBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw EpubTooLargeException("EPUB entry exceeds $maxBytes bytes")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /** Rejects DRM-protected books while allowing harmless font obfuscation in encryption.xml. */
    fun checkNotDrm(zip: ZipFile) {
        if (findEntry(zip, "META-INF/rights.xml") != null) {
            throw EpubDrmException("DRM rights.xml present")
        }
        val encEntry = findEntry(zip, "META-INF/encryption.xml") ?: return
        val xml = runCatching { readTextBounded(zip, encEntry, 256 * 1024) }.getOrNull() ?: return
        var inEncryptedData = false
        var isFontObfuscation = false
        var targetRef: String? = null
        MiniHtmlTokenizer.tokenize(xml) { token ->
            when (token) {
                is XmlToken.OpenTag -> when (token.localName) {
                    "encrypteddata" -> {
                        inEncryptedData = true
                        isFontObfuscation = false
                        targetRef = null
                    }
                    "encryptionmethod" -> if (inEncryptedData) {
                        val algo = token.attr("algorithm").orEmpty()
                        if (isFontObfuscationAlgo(algo)) isFontObfuscation = true
                    }
                    "cipherreference" -> if (inEncryptedData) {
                        targetRef = token.attr("uri")
                    }
                }
                is XmlToken.CloseTag -> if (token.localName == "encrypteddata" && inEncryptedData) {
                    val lowerRef = targetRef?.lowercase(Locale.US).orEmpty()
                    val isFont = lowerRef.endsWith(".otf") || lowerRef.endsWith(".ttf") ||
                        lowerRef.endsWith(".woff") || lowerRef.endsWith(".woff2")
                    if (!isFontObfuscation && !isFont) {
                        throw EpubDrmException("Encrypted EPUB content detected")
                    }
                    inEncryptedData = false
                }
                is XmlToken.Text -> Unit
            }
        }
    }

    /** Extracts a single image entry into [targetDir] using a deterministic safe filename. */
    fun extractImage(epubFile: File, zipPath: String, targetDir: File): File? {
        val normalized = normalizeZipPath(zipPath) ?: return null
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.exists()) return null
        val rawName = normalized.substringAfterLast('/')
        val safeBase = DocumentFiles.sanitizeFileName(rawName, "image.bin")
        val prefix = shortHash("${epubFile.absolutePath}:$normalized")
        val target = DocumentFiles.safeChildFile(targetDir, "${prefix}_$safeBase", "${prefix}_image.bin")
        ZipFile(epubFile).use { zip ->
            val entry = findEntry(zip, normalized) ?: return null
            if (entry.isDirectory) return null
            val temp = File(targetDir, ".${target.name}.${System.nanoTime()}.part")
            try {
                var total = 0L
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_IMAGE_BYTES) {
                                throw EpubTooLargeException("Image exceeds limit")
                            }
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                if (temp.renameTo(target) || target.isFile) {
                    temp.delete()
                    return target
                }
                temp.delete()
                return null
            } catch (ex: Exception) {
                temp.delete()
                throw ex
            }
        }
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
        val hex = "0123456789abcdef"
        val chars = CharArray(12)
        for (i in 0 until 6) {
            val b = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[b ushr 4]
            chars[i * 2 + 1] = hex[b and 0x0F]
        }
        return String(chars)
    }
}

internal object EpubParser {
    private const val TITLE_SCAN_CHAPTER_LIMIT = 120
    private const val TITLE_SCAN_MAX_BYTES = 16 * 1024

    private class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val isNav: Boolean,
    )

    fun parseMetadata(file: File): EpubBook {
        ZipFile(file).use { zip ->
            EpubZip.checkNotDrm(zip)
            val opfPath = findOpfPath(zip) ?: throw IOException("Missing OPF package document")
            val opfEntry = EpubZip.findEntry(zip, opfPath) ?: throw IOException("OPF entry not found")
            val opfXml = EpubZip.readTextBounded(zip, opfEntry)

            var bookTitle: String? = null
            var bookAuthor: String? = null
            val manifest = LinkedHashMap<String, ManifestItem>()
            val spineIds = ArrayList<String>()
            var ncxId: String? = null
            var inTitle = false
            var inCreator = false
            val textBuf = StringBuilder()

            MiniHtmlTokenizer.tokenize(opfXml) { token ->
                when (token) {
                    is XmlToken.OpenTag -> when (token.localName) {
                        "title" -> if (bookTitle == null && !token.selfClosing) {
                            inTitle = true
                            textBuf.setLength(0)
                        }
                        "creator" -> if (bookAuthor == null && !token.selfClosing) {
                            inCreator = true
                            textBuf.setLength(0)
                        }
                        "item" -> {
                            val id = token.attr("id").orEmpty()
                            val rawHref = token.attr("href").orEmpty()
                            val mediaType = token.attr("media-type").orEmpty().lowercase(Locale.US)
                            val isNav = hasWhitespaceToken(token.attr("properties"), "nav")
                            val resolved = EpubZip.resolveRelative(opfPath, rawHref)
                            if (id.isNotEmpty() && resolved != null) {
                                manifest[id] = ManifestItem(id, resolved, mediaType, isNav)
                            }
                        }
                        "spine" -> ncxId = token.attr("toc")
                        "itemref" -> {
                            val idref = token.attr("idref").orEmpty()
                            if (idref.isNotEmpty()) spineIds.add(idref)
                        }
                    }
                    is XmlToken.CloseTag -> when (token.localName) {
                        "title" -> if (inTitle) {
                            inTitle = false
                            val candidate = textBuf.toString().trim()
                            if (candidate.isNotEmpty()) bookTitle = candidate
                        }
                        "creator" -> if (inCreator) {
                            inCreator = false
                            val candidate = textBuf.toString().trim()
                            if (candidate.isNotEmpty()) bookAuthor = candidate
                        }
                    }
                    is XmlToken.Text -> if (inTitle || inCreator) textBuf.append(token.value)
                }
            }

            val tocTitles = LinkedHashMap<String, String>()
            val navItem = manifest.values.firstOrNull { it.isNav }
            if (navItem != null) {
                parseNavTitles(zip, navItem.href, tocTitles)
            }
            if (tocTitles.isEmpty()) {
                val ncxItem = ncxId?.let { manifest[it] }
                    ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
                if (ncxItem != null) {
                    parseNcxTitles(zip, ncxItem.href, tocTitles)
                }
            }

            val chapters = ArrayList<EpubChapter>()
            val scanTitles = spineIds.size <= TITLE_SCAN_CHAPTER_LIMIT
            for (idref in spineIds) {
                val item = manifest[idref] ?: continue
                if (!isReadableContent(item)) continue
                val tocTitle = tocTitles[item.href]
                    ?: tocTitles.entries.firstOrNull { it.key.equals(item.href, ignoreCase = true) }?.value
                val finalTitle = tocTitle?.takeIf { it.isNotBlank() }
                    ?: if (scanTitles) extractHeadingTitle(zip, item.href).orEmpty() else ""
                chapters.add(
                    EpubChapter(
                        index = chapters.size,
                        title = finalTitle,
                        href = item.href,
                        mediaType = item.mediaType,
                    ),
                )
            }

            return EpubBook(
                file = file,
                title = bookTitle?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension.ifEmpty { file.name },
                author = bookAuthor?.takeIf { it.isNotBlank() },
                chapters = chapters,
            )
        }
    }

    private fun findOpfPath(zip: ZipFile): String? {
        val container = EpubZip.findEntry(zip, "META-INF/container.xml")
        if (container != null) {
            val xml = EpubZip.readTextBounded(zip, container, 256 * 1024)
            var found: String? = null
            MiniHtmlTokenizer.tokenize(xml) { token ->
                if (found == null && token is XmlToken.OpenTag && token.localName == "rootfile") {
                    val path = token.attr("full-path")
                    if (!path.isNullOrBlank()) found = EpubZip.normalizeZipPath(path)
                }
            }
            if (found != null) return found
        }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && entry.name.lowercase(Locale.US).endsWith(".opf")) {
                return EpubZip.normalizeZipPath(entry.name)
            }
        }
        return null
    }

    private fun parseNavTitles(zip: ZipFile, navPath: String, out: MutableMap<String, String>) {
        val entry = EpubZip.findEntry(zip, navPath) ?: return
        val xml = runCatching { EpubZip.readTextBounded(zip, entry) }.getOrNull() ?: return
        val tocMap = LinkedHashMap<String, String>()
        val fallbackMap = LinkedHashMap<String, String>()
        var navDepth = 0
        var inTocNav = false
        var currentHref: String? = null
        val linkText = StringBuilder()

        MiniHtmlTokenizer.tokenize(xml) { token ->
            when (token) {
                is XmlToken.OpenTag -> when (token.localName) {
                    "nav" -> if (!token.selfClosing) {
                        navDepth++
                        val epubType = token.attr("epub:type") ?: token.attr("type") ?: ""
                        if (hasWhitespaceToken(epubType, "toc")) {
                            inTocNav = true
                        }
                    }
                    "a" -> if (navDepth > 0 && !token.selfClosing) {
                        val rawHref = token.attr("href")
                        if (!rawHref.isNullOrBlank() && !rawHref.startsWith('#')) {
                            currentHref = EpubZip.resolveRelative(navPath, rawHref)
                            linkText.setLength(0)
                        }
                    }
                }
                is XmlToken.CloseTag -> when (token.localName) {
                    "a" -> {
                        val href = currentHref
                        currentHref = null
                        if (href != null) {
                            val title = collapseWhitespace(linkText.toString())
                            if (title.isNotEmpty()) {
                                val target = if (inTocNav) tocMap else fallbackMap
                                if (!target.containsKey(href)) target[href] = title
                            }
                        }
                    }
                    "nav" -> if (navDepth > 0) {
                        navDepth--
                        if (navDepth == 0) inTocNav = false
                    }
                }
                is XmlToken.Text -> if (currentHref != null) linkText.append(token.value)
            }
        }
        out.putAll(if (tocMap.isNotEmpty()) tocMap else fallbackMap)
    }

    private fun parseNcxTitles(zip: ZipFile, ncxPath: String, out: MutableMap<String, String>) {
        val entry = EpubZip.findEntry(zip, ncxPath) ?: return
        val xml = runCatching { EpubZip.readTextBounded(zip, entry) }.getOrNull() ?: return
        val labels = ArrayList<String>()
        var currentLabel = StringBuilder()
        var readingLabelText = false
        var inNavLabel = false

        MiniHtmlTokenizer.tokenize(xml) { token ->
            when (token) {
                is XmlToken.OpenTag -> when (token.localName) {
                    "navpoint" -> if (!token.selfClosing) labels.add("")
                    "navlabel" -> if (!token.selfClosing) inNavLabel = true
                    "text" -> if (inNavLabel && !token.selfClosing) {
                        readingLabelText = true
                        currentLabel.setLength(0)
                    }
                    "content" -> if (labels.isNotEmpty()) {
                        val rawSrc = token.attr("src").orEmpty()
                        val resolved = EpubZip.resolveRelative(ncxPath, rawSrc)
                        val title = labels.lastOrNull().orEmpty()
                        if (resolved != null && title.isNotEmpty()) {
                            if (!out.containsKey(resolved)) out[resolved] = title
                        }
                    }
                }
                is XmlToken.CloseTag -> when (token.localName) {
                    "text" -> if (readingLabelText) {
                        readingLabelText = false
                        val title = collapseWhitespace(currentLabel.toString())
                        if (title.isNotEmpty() && labels.isNotEmpty()) {
                            labels[labels.lastIndex] = title
                        }
                    }
                    "navlabel" -> inNavLabel = false
                    "navpoint" -> if (labels.isNotEmpty()) labels.removeAt(labels.lastIndex)
                }
                is XmlToken.Text -> if (readingLabelText) currentLabel.append(token.value)
            }
        }
    }

    private fun extractHeadingTitle(zip: ZipFile, href: String): String? {
        val entry = EpubZip.findEntry(zip, href) ?: return null
        val bytes = runCatching {
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(TITLE_SCAN_MAX_BYTES)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read <= 0) break
                    total += read
                }
                String(buffer, 0, total, StandardCharsets.UTF_8)
            }
        }.getOrNull() ?: return null
        var heading: String? = null
        var htmlTitle: String? = null
        var activeTag: String? = null
        val buf = StringBuilder()
        MiniHtmlTokenizer.tokenize(bytes) { token ->
            if (heading != null) return@tokenize
            when (token) {
                is XmlToken.OpenTag -> if (activeTag == null && !token.selfClosing &&
                    (token.localName == "h1" || token.localName == "h2" || token.localName == "title")
                ) {
                    activeTag = token.localName
                    buf.setLength(0)
                }
                is XmlToken.CloseTag -> if (token.localName == activeTag) {
                    val text = collapseWhitespace(buf.toString())
                    if (text.isNotEmpty()) {
                        if (activeTag == "title") {
                            if (htmlTitle == null) htmlTitle = text
                        } else {
                            heading = text
                        }
                    }
                    activeTag = null
                }
                is XmlToken.Text -> if (activeTag != null) buf.append(token.value)
            }
        }
        return heading ?: htmlTitle
    }

    private fun isReadableContent(item: ManifestItem): Boolean {
        if (item.mediaType == "application/xhtml+xml" || item.mediaType == "text/html") return true
        val lower = item.href.lowercase(Locale.US)
        return lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
    }

    private fun hasWhitespaceToken(raw: String?, expected: String): Boolean {
        if (raw.isNullOrEmpty()) return false
        var i = 0
        val len = raw.length
        while (i < len) {
            while (i < len && raw[i].isWhitespace()) i++
            val start = i
            while (i < len && !raw[i].isWhitespace()) i++
            if (i > start && raw.substring(start, i).equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun collapseWhitespace(raw: String): String {
        val sb = StringBuilder(raw.length)
        var pending = false
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch.isWhitespace() || ch == '\u00A0') {
                if (sb.isNotEmpty()) pending = true
            } else {
                if (pending) {
                    sb.append(' ')
                    pending = false
                }
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}

internal object EpubChapterParser {
    private const val CHUNK_TARGET_UTF16 = 12 * 1024
    private fun isSkipTag(name: String): Boolean =
        "|head|script|style|rt|rp|noscript|".contains("|$name|")

    private fun isBlockTag(name: String): Boolean =
        "|p|div|section|article|header|footer|main|aside|nav|h1|h2|h3|h4|h5|h6|blockquote|pre|ul|ol|li|tr|figure|figcaption|".contains("|$name|")

    private fun isImageExt(ext: String): Boolean =
        "|jpg|jpeg|png|gif|webp|bmp|svg|".contains("|$ext|")

    private fun inlineSpanForTag(name: String): EpubSpanType? = when (name) {
        "b", "strong" -> EpubSpanType.BOLD
        "i", "em" -> EpubSpanType.ITALIC
        "s", "del", "strike" -> EpubSpanType.STRIKE
        "code", "kbd", "samp" -> EpubSpanType.CODE
        else -> null
    }

    private class OpenSpan(val type: EpubSpanType, val start: Int, val target: String = "")
    private class ListState(val ordered: Boolean, var nextIndex: Int = 1)

    fun parseChapter(
        file: File,
        chapterHref: String,
        illustrationLabel: (alt: String, isCover: Boolean) -> String = { alt, isCover ->
            when {
                alt.isNotBlank() -> "[Illustration: $alt]"
                isCover -> "[Cover image]"
                else -> "[Illustration]"
            }
        },
    ): EpubChapterContent {
        val xhtml = ZipFile(file).use { zip ->
            val entry = EpubZip.findEntry(zip, chapterHref) ?: throw IOException("Chapter not found: $chapterHref")
            EpubZip.readTextBounded(zip, entry)
        }
        return parseXhtml(xhtml, chapterHref, illustrationLabel)
    }

    fun parseXhtml(
        xhtml: String,
        chapterHref: String,
        illustrationLabel: (alt: String, isCover: Boolean) -> String = { alt, isCover ->
            when {
                alt.isNotBlank() -> "[Illustration: $alt]"
                isCover -> "[Cover image]"
                else -> "[Illustration]"
            }
        },
    ): EpubChapterContent {
        val out = StringBuilder()
        val spans = ArrayList<EpubSpan>()
        val openSpans = ArrayList<OpenSpan>()
        val skipStack = ArrayList<String>()
        val listStack = ArrayList<ListState>()
        var preDepth = 0
        var inSvg = false
        var insideAnchorImagePath: String? = null
        var pendingSpace = false
        val isCoverChapter = chapterHref.lowercase(Locale.US).contains("cover")

        fun ensureNewline(doubleBreak: Boolean = false) {
            pendingSpace = false
            // Trim trailing spaces at end of line before inserting paragraph break.
            while (out.isNotEmpty() && (out[out.length - 1] == ' ' || out[out.length - 1] == '\t')) {
                out.setLength(out.length - 1)
            }
            if (out.isEmpty()) return
            var trailingNewlines = 0
            var i = out.length - 1
            while (i >= 0 && out[i] == '\n') {
                trailingNewlines++
                i--
            }
            val needed = if (doubleBreak) 2 else 1
            repeat((needed - trailingNewlines).coerceAtLeast(0)) { out.append('\n') }
        }

        fun appendPlainText(raw: String) {
            if (raw.isEmpty()) return
            if (preDepth > 0) {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(raw.replace("\r\n", "\n").replace('\r', '\n'))
                return
            }
            for (ch in raw) {
                when (ch) {
                    ' ', '\t', '\r', '\n', '\u000C' -> {
                        if (out.isNotEmpty() && out[out.length - 1] != '\n') pendingSpace = true
                    }
                    else -> {
                        if (pendingSpace) {
                            if (out.isNotEmpty() && out[out.length - 1] != '\n' && out[out.length - 1] != ' ') {
                                out.append(' ')
                            }
                            pendingSpace = false
                        }
                        out.append(ch)
                    }
                }
            }
        }

        fun emitImagePlaceholder(rawSrc: String, alt: String) {
            val cleanSrc = rawSrc.trim()
            if (cleanSrc.isEmpty() || cleanSrc.startsWith("data:", ignoreCase = true)) return
            val resolved = EpubZip.resolveRelative(chapterHref, cleanSrc) ?: return
            val lowerAlt = alt.lowercase(Locale.US)
            val isCover = isCoverChapter || resolved.lowercase(Locale.US).contains("cover") || lowerAlt.contains("cover")
            val label = illustrationLabel(alt.trim(), isCover)
            if (label.isEmpty()) return
            if (out.isNotEmpty() && out[out.length - 1] != '\n' && out[out.length - 1] != ' ') {
                pendingSpace = true
            }
            if (pendingSpace) {
                out.append(' ')
                pendingSpace = false
            }
            val start = out.length
            out.append(label)
            spans.add(EpubSpan(EpubSpanType.IMAGE, start, out.length, resolved))
            if (inSvg) ensureNewline()
        }

        fun pushSpan(type: EpubSpanType, target: String = "") {
            openSpans.add(OpenSpan(type, out.length, target))
        }

        fun popSpan(type: EpubSpanType) {
            val iter = openSpans.size - 1
            for (idx in iter downTo 0) {
                if (openSpans[idx].type == type) {
                    val popped = openSpans.removeAt(idx)
                    var end = out.length
                    while (end > popped.start && out[end - 1].isWhitespace()) end--
                    var start = popped.start
                    while (start < end && out[start].isWhitespace()) start++
                    if (end > start) spans.add(EpubSpan(popped.type, start, end, popped.target))
                    return
                }
            }
        }

        MiniHtmlTokenizer.tokenize(xhtml) { token ->
            when (token) {
                is XmlToken.OpenTag -> {
                    val name = token.localName
                    if (skipStack.isNotEmpty()) {
                        if (name == skipStack.last() && !token.selfClosing) skipStack.add(name)
                        return@tokenize
                    }
                    if (isSkipTag(name)) {
                        if (!token.selfClosing) skipStack.add(name)
                        return@tokenize
                    }
                    when (name) {
                        "svg" -> if (!token.selfClosing) inSvg = true
                        "br" -> {
                            ensureNewline(doubleBreak = false)
                        }
                        "hr" -> {
                            ensureNewline(doubleBreak = true)
                        }
                        "img" -> {
                            val src = token.attr("src").orEmpty()
                            val alt = token.attr("alt").orEmpty()
                            if (src.isNotEmpty()) {
                                emitImagePlaceholder(src, alt)
                                insideAnchorImagePath = src
                            }
                        }
                        "image" -> {
                            // SVG cover/illustration image element.
                            val src = token.attr("xlink:href") ?: token.attr("href").orEmpty()
                            val alt = token.attr("aria-label") ?: token.attr("alt").orEmpty()
                            if (src.isNotEmpty()) emitImagePlaceholder(src, alt)
                        }
                        "pre" -> {
                            ensureNewline(doubleBreak = true)
                            if (!token.selfClosing) {
                                preDepth++
                                pushSpan(EpubSpanType.CODE)
                            }
                        }
                        "ul" -> {
                            ensureNewline(doubleBreak = false)
                            if (!token.selfClosing) listStack.add(ListState(ordered = false))
                        }
                        "ol" -> {
                            ensureNewline(doubleBreak = false)
                            if (!token.selfClosing) listStack.add(ListState(ordered = true))
                        }
                        "li" -> {
                            ensureNewline(doubleBreak = false)
                            val list = listStack.lastOrNull()
                            val prefix = if (list?.ordered == true) "${list.nextIndex++}.  " else "•  "
                            appendPlainText(prefix)
                        }
                        "h1", "h2" -> {
                            ensureNewline(doubleBreak = true)
                            if (!token.selfClosing) pushSpan(EpubSpanType.HEADING_LARGE)
                        }
                        "h3", "h4", "h5", "h6" -> {
                            ensureNewline(doubleBreak = true)
                            if (!token.selfClosing) pushSpan(EpubSpanType.HEADING_SMALL)
                        }
                        "blockquote" -> {
                            ensureNewline(doubleBreak = true)
                            if (!token.selfClosing) pushSpan(EpubSpanType.QUOTE)
                        }
                        "p", "div", "section", "article", "header", "footer", "main", "aside", "tr", "figure", "figcaption" -> {
                            ensureNewline(doubleBreak = name == "p" || name == "figure")
                        }
                        "b", "strong", "i", "em", "s", "del", "strike", "code", "kbd", "samp" ->
                            if (!token.selfClosing) inlineSpanForTag(name)?.let { pushSpan(it) }
                        "a" -> if (!token.selfClosing) {
                            insideAnchorImagePath = null
                            val rawHref = token.attr("href").orEmpty().trim()
                            when {
                                rawHref.startsWith("http://", ignoreCase = true) ||
                                    rawHref.startsWith("https://", ignoreCase = true) ||
                                    rawHref.startsWith("mailto:", ignoreCase = true) -> {
                                    pushSpan(EpubSpanType.EXTERNAL_LINK, rawHref)
                                }
                                rawHref.isNotEmpty() && !rawHref.startsWith('#') &&
                                    !rawHref.startsWith("javascript:", ignoreCase = true) -> {
                                    val resolved = EpubZip.resolveRelative(chapterHref, rawHref)
                                    if (resolved != null) {
                                        val ext = resolved.substringAfterLast('.', "").lowercase(Locale.US)
                                        if (isImageExt(ext)) {
                                            pushSpan(EpubSpanType.IMAGE, resolved)
                                        } else {
                                            pushSpan(EpubSpanType.INTERNAL_LINK, resolved)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                is XmlToken.CloseTag -> {
                    val name = token.localName
                    if (skipStack.isNotEmpty()) {
                        if (name == skipStack.last()) skipStack.removeAt(skipStack.lastIndex)
                        return@tokenize
                    }
                    when (name) {
                        "svg" -> inSvg = false
                        "pre" -> {
                            popSpan(EpubSpanType.CODE)
                            if (preDepth > 0) preDepth--
                            ensureNewline(doubleBreak = true)
                        }
                        "ul", "ol" -> {
                            if (listStack.isNotEmpty()) listStack.removeAt(listStack.lastIndex)
                            ensureNewline(doubleBreak = false)
                        }
                        "h1", "h2" -> {
                            popSpan(EpubSpanType.HEADING_LARGE)
                            ensureNewline(doubleBreak = true)
                        }
                        "h3", "h4", "h5", "h6" -> {
                            popSpan(EpubSpanType.HEADING_SMALL)
                            ensureNewline(doubleBreak = true)
                        }
                        "blockquote" -> {
                            popSpan(EpubSpanType.QUOTE)
                            ensureNewline(doubleBreak = true)
                        }
                        "b", "strong", "i", "em", "s", "del", "strike", "code", "kbd", "samp" ->
                            inlineSpanForTag(name)?.let { popSpan(it) }
                        "a" -> {
                            if (insideAnchorImagePath != null) {
                                // Drop wrapping link span when inner <img> already emitted an IMAGE span.
                                discardTopLinkSpan(openSpans)
                                insideAnchorImagePath = null
                            } else {
                                popSpan(EpubSpanType.EXTERNAL_LINK)
                                popSpan(EpubSpanType.INTERNAL_LINK)
                                popSpan(EpubSpanType.IMAGE)
                            }
                        }
                        else -> if (isBlockTag(name)) ensureNewline(doubleBreak = name == "p" || name == "figure")
                    }
                }
                is XmlToken.Text -> {
                    if (skipStack.isEmpty()) appendPlainText(token.value)
                }
            }
        }

        // Flush any unclosed formatting spans cleanly.
        while (openSpans.isNotEmpty()) {
            val popped = openSpans.removeAt(openSpans.lastIndex)
            var end = out.length
            while (end > popped.start && out[end - 1].isWhitespace()) end--
            var start = popped.start
            while (start < end && out[start].isWhitespace()) start++
            if (end > start) spans.add(EpubSpan(popped.type, start, end, popped.target))
        }

        while (out.isNotEmpty() && out[out.length - 1].isWhitespace()) {
            out.setLength(out.length - 1)
        }
        val fullText = out.toString()
        if (fullText.isEmpty()) {
            return EpubChapterContent(emptyList(), 0L)
        }
        return chunkText(fullText, spans)
    }

    private fun discardTopLinkSpan(openSpans: ArrayList<OpenSpan>) {
        for (idx in openSpans.size - 1 downTo 0) {
            when (openSpans[idx].type) {
                EpubSpanType.EXTERNAL_LINK, EpubSpanType.INTERNAL_LINK, EpubSpanType.IMAGE -> {
                    openSpans.removeAt(idx)
                    return
                }
                else -> Unit
            }
        }
    }

    private fun chunkText(fullText: String, allSpans: List<EpubSpan>): EpubChapterContent {
        val sortedSpans = allSpans.sortedBy { it.start }
        val chunks = ArrayList<EpubChunk>()
        var offset = 0
        var charCursor = 0L
        while (offset < fullText.length) {
            var end = (offset + CHUNK_TARGET_UTF16).coerceAtMost(fullText.length)
            if (end < fullText.length) {
                val lowerBound = offset + (CHUNK_TARGET_UTF16 / 2)
                val nl = fullText.lastIndexOf('\n', end - 1)
                if (nl >= lowerBound) {
                    end = nl + 1
                } else {
                    end = fullText.codePointBoundary(end)
                }
            }
            if (end <= offset) end = (offset + 1).coerceAtMost(fullText.length)
            val slice = fullText.substring(offset, end)
            val sliceChars = slice.codePointCount(0, slice.length).toLong()
            val chunkSpans = ArrayList<EpubSpan>()
            for (span in sortedSpans) {
                if (span.end <= offset) continue
                if (span.start >= end) break
                val s = (span.start - offset).coerceIn(0, slice.length)
                val e = (span.end - offset).coerceIn(s, slice.length)
                if (e > s) chunkSpans.add(EpubSpan(span.type, s, e, span.target))
            }
            chunks.add(EpubChunk(charCursor, sliceChars, slice, chunkSpans))
            charCursor += sliceChars
            offset = end
        }
        return EpubChapterContent(chunks, charCursor)
    }
}

internal sealed class XmlToken {
    class OpenTag(
        val rawName: String,
        val localName: String,
        val attributes: Map<String, String>,
        val selfClosing: Boolean,
    ) : XmlToken() {
        fun attr(name: String): String? = attributes[name.lowercase(Locale.US)]
    }

    class CloseTag(val rawName: String, val localName: String) : XmlToken()
    class Text(val value: String) : XmlToken()
}

/**
 * Minimal pure-Kotlin XML/XHTML tokenizer:
 * - Zero external entity / DTD resolution (safe against XXE and offline).
 * - Tolerates unclosed HTML void elements and decodes common HTML named/numeric entities.
 */
internal object MiniHtmlTokenizer {
    private fun isVoidTag(name: String): Boolean =
        "|area|base|br|col|embed|hr|img|input|link|meta|param|source|track|wbr|".contains("|$name|")

    // Packed NUL-separated key/value pairs (keeps bytecode compact compared with a large when/map).
    private const val NAMED_ENTITIES =
        "amp\u0000&\u0000lt\u0000<\u0000gt\u0000>\u0000quot\u0000\"\u0000apos\u0000'\u0000" +
            "nbsp\u0000\u00A0\u0000ensp\u0000\u2002\u0000emsp\u0000\u2003\u0000thinsp\u0000\u2009\u0000" +
            "ndash\u0000\u2013\u0000mdash\u0000\u2014\u0000hellip\u0000\u2026\u0000" +
            "lsquo\u0000\u2018\u0000rsquo\u0000\u2019\u0000ldquo\u0000\u201C\u0000rdquo\u0000\u201D\u0000" +
            "sbquo\u0000\u201A\u0000bdquo\u0000\u201E\u0000laquo\u0000\u00AB\u0000raquo\u0000\u00BB\u0000" +
            "copy\u0000\u00A9\u0000reg\u0000\u00AE\u0000trade\u0000\u2122\u0000middot\u0000\u00B7\u0000" +
            "bull\u0000\u2022\u0000times\u0000\u00D7\u0000divide\u0000\u00F7\u0000minus\u0000\u2212\u0000" +
            "plusmn\u0000\u00B1\u0000deg\u0000\u00B0\u0000sect\u0000\u00A7\u0000para\u0000\u00B6\u0000" +
            "dagger\u0000\u2020\u0000Dagger\u0000\u2021\u0000prime\u0000\u2032\u0000Prime\u0000\u2033\u0000" +
            "euro\u0000\u20AC\u0000pound\u0000\u00A3\u0000yen\u0000\u00A5\u0000cent\u0000\u00A2\u0000" +
            "shy\u0000\u0000zwj\u0000\u200D\u0000zwnj\u0000\u200C"

    private fun lookupNamedEntity(name: String): String? {
        var pos = 0
        val len = NAMED_ENTITIES.length
        var fallback: String? = null
        while (pos < len) {
            val kEnd = NAMED_ENTITIES.indexOf('\u0000', pos)
            if (kEnd < 0) break
            val vStart = kEnd + 1
            val vEnd = NAMED_ENTITIES.indexOf('\u0000', vStart).let { if (it < 0) len else it }
            val kLen = kEnd - pos
            if (kLen == name.length) {
                if (NAMED_ENTITIES.regionMatches(pos, name, 0, kLen, ignoreCase = false)) {
                    return NAMED_ENTITIES.substring(vStart, vEnd)
                }
                if (fallback == null && NAMED_ENTITIES.regionMatches(pos, name, 0, kLen, ignoreCase = true)) {
                    fallback = NAMED_ENTITIES.substring(vStart, vEnd)
                }
            }
            pos = vEnd + 1
        }
        return fallback
    }

    fun tokenize(input: String, onToken: (XmlToken) -> Unit) {
        val len = input.length
        var i = 0
        while (i < len) {
            val lt = input.indexOf('<', i)
            if (lt < 0) {
                emitText(input.substring(i), onToken)
                break
            }
            if (lt > i) emitText(input.substring(i, lt), onToken)
            if (lt + 1 >= len) {
                emitText("<", onToken)
                break
            }
            when {
                input.startsWith("<!--", lt) -> {
                    val end = input.indexOf("-->", lt + 4)
                    i = if (end < 0) len else end + 3
                }
                input.startsWith("<![CDATA[", lt) -> {
                    val end = input.indexOf("]]>", lt + 9)
                    if (end < 0) {
                        onToken(XmlToken.Text(input.substring(lt + 9)))
                        i = len
                    } else {
                        onToken(XmlToken.Text(input.substring(lt + 9, end)))
                        i = end + 3
                    }
                }
                input.startsWith("<?", lt) -> {
                    val end = input.indexOf("?>", lt + 2)
                    i = if (end < 0) len else end + 2
                }
                input.startsWith("<!", lt) -> {
                    i = skipDeclaration(input, lt + 2)
                }
                input[lt + 1] == '/' -> {
                    val gt = input.indexOf('>', lt + 2)
                    if (gt < 0) break
                    val raw = input.substring(lt + 2, gt).trim()
                    if (raw.isNotEmpty()) {
                        val lower = raw.lowercase(Locale.US)
                        val local = lower.substringAfter(':')
                        onToken(XmlToken.CloseTag(raw, local))
                    }
                    i = gt + 1
                }
                else -> {
                    val nextChar = input[lt + 1]
                    if (!nextChar.isLetter() && nextChar != '_' && nextChar != ':') {
                        emitText("<", onToken)
                        i = lt + 1
                        continue
                    }
                    val gt = findTagEnd(input, lt + 1)
                    if (gt < 0) break
                    val inner = input.substring(lt + 1, gt)
                    val selfClosingExplicit = inner.trimEnd().endsWith('/')
                    val content = if (selfClosingExplicit) inner.trimEnd().dropLast(1) else inner
                    val parsed = parseOpenTag(content, selfClosingExplicit)
                    if (parsed != null) onToken(parsed)
                    i = gt + 1
                }
            }
        }
    }

    private fun skipDeclaration(input: String, start: Int): Int {
        var i = start
        var bracketDepth = 0
        var quote: Char? = null
        while (i < input.length) {
            val ch = input[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '"', '\'' -> quote = ch
                '[' -> bracketDepth++
                ']' -> if (bracketDepth > 0) bracketDepth--
                '>' -> if (bracketDepth == 0) return i + 1
            }
            i++
        }
        return input.length
    }

    private fun findTagEnd(input: String, start: Int): Int {
        var i = start
        var quote: Char? = null
        while (i < input.length) {
            val ch = input[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '"', '\'' -> quote = ch
                '>' -> return i
            }
            i++
        }
        return -1
    }

    private fun parseOpenTag(content: String, explicitSelfClosing: Boolean): XmlToken.OpenTag? {
        val len = content.length
        var i = 0
        while (i < len && content[i].isWhitespace()) i++
        val nameStart = i
        while (i < len && !content[i].isWhitespace() && content[i] != '/') i++
        if (i <= nameStart) return null
        val rawName = content.substring(nameStart, i)
        val lower = rawName.lowercase(Locale.US)
        val local = lower.substringAfter(':')
        val attrs = HashMap<String, String>()
        while (i < len) {
            while (i < len && content[i].isWhitespace()) i++
            if (i >= len || content[i] == '/') break
            val keyStart = i
            while (i < len && !content[i].isWhitespace() && content[i] != '=' && content[i] != '/') i++
            val key = content.substring(keyStart, i).lowercase(Locale.US)
            while (i < len && content[i].isWhitespace()) i++
            var value = ""
            if (i < len && content[i] == '=') {
                i++
                while (i < len && content[i].isWhitespace()) i++
                if (i < len && (content[i] == '"' || content[i] == '\'')) {
                    val q = content[i++]
                    val valStart = i
                    while (i < len && content[i] != q) i++
                    value = decodeEntities(content.substring(valStart, i))
                    if (i < len && content[i] == q) i++
                } else {
                    val valStart = i
                    while (i < len && !content[i].isWhitespace() && content[i] != '/') i++
                    value = decodeEntities(content.substring(valStart, i))
                }
            }
            if (key.isNotEmpty()) attrs[key] = value
        }
        val selfClosing = explicitSelfClosing || isVoidTag(local)
        return XmlToken.OpenTag(rawName, local, attrs, selfClosing)
    }

    private fun emitText(raw: String, onToken: (XmlToken) -> Unit) {
        if (raw.isEmpty()) return
        onToken(XmlToken.Text(decodeEntities(raw)))
    }

    fun decodeEntities(text: String): String {
        val firstAmp = text.indexOf('&')
        if (firstAmp < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val amp = text.indexOf('&', i)
            if (amp < 0) {
                sb.append(text, i, text.length)
                break
            }
            sb.append(text, i, amp)
            val semi = text.indexOf(';', amp + 1)
            if (semi < 0 || semi - amp > 12) {
                sb.append('&')
                i = amp + 1
                continue
            }
            val entity = text.substring(amp + 1, semi)
            val decoded = when {
                entity.startsWith("#x", ignoreCase = true) -> {
                    entity.substring(2).toIntOrNull(16)?.takeIf { Character.isValidCodePoint(it) }?.let {
                        String(Character.toChars(it))
                    }
                }
                entity.startsWith("#") -> {
                    entity.substring(1).toIntOrNull(10)?.takeIf { Character.isValidCodePoint(it) }?.let {
                        String(Character.toChars(it))
                    }
                }
                else -> lookupNamedEntity(entity)
            }
            if (decoded != null) {
                sb.append(decoded)
                i = semi + 1
            } else {
                sb.append('&')
                i = amp + 1
            }
        }
        return sb.toString()
    }
}
