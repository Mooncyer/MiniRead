package mini.read

import java.io.File
import java.io.IOException
import java.util.Locale

internal object ReadingPrefKeys {
    const val PROGRESS_PREFIX = "progress:"
    const val SCROLL_RATIO_PREFIX = "scroll-ratio:"
    const val VIEWPORT_RATIO_PREFIX = "viewport-ratio:"
    const val JUMP_BYTE_PREFIX = "jump-byte:"
    const val PINNED_AT_PREFIX = "pinned-at:"
    const val LAST_OPENED_PREFIX = "last-opened:"

    fun progress(path: String): String = PROGRESS_PREFIX + path
    fun scrollRatio(path: String): String = SCROLL_RATIO_PREFIX + path
    fun viewportRatio(path: String): String = VIEWPORT_RATIO_PREFIX + path
    fun jumpByte(path: String): String = JUMP_BYTE_PREFIX + path
    fun pinnedAt(path: String): String = PINNED_AT_PREFIX + path
    fun lastOpened(path: String): String = LAST_OPENED_PREFIX + path

    /** Reading progress keys cleared when a document's content is overwritten. */
    fun allFor(path: String): List<String> = listOf(
        progress(path),
        scrollRatio(path),
        viewportRatio(path),
        jumpByte(path),
    )

    /** Document metadata keys preserved across edits and cleared only on deletion. */
    fun metaFor(path: String): List<String> = listOf(
        pinnedAt(path),
        lastOpened(path),
    )

    /** All per-document preference keys migrated on rename and removed on deletion. */
    fun allDocumentKeysFor(path: String): List<String> = allFor(path) + metaFor(path)

    /** Copies progress and metadata entries from [oldPath] to [newPath] and deletes the old entries. */
    fun migrate(
        oldPath: String,
        newPath: String,
        readValue: (String) -> Any?,
        writeValue: (String, Any) -> Unit,
        removeKey: (String) -> Unit,
    ) {
        if (oldPath == newPath) return
        val oldKeys = allDocumentKeysFor(oldPath)
        val newKeys = allDocumentKeysFor(newPath)
        for (index in oldKeys.indices) {
            val oldKey = oldKeys[index]
            val newKey = newKeys[index]
            val value = readValue(oldKey)
            if (value != null) {
                writeValue(newKey, value)
            } else {
                removeKey(newKey)
            }
            removeKey(oldKey)
        }
    }
}

internal object DocumentFiles {
    private val INVALID_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private const val MAX_FILE_NAME_BYTES = 200
    private val UNIQUE_LOCK = Any()

    fun isSupportedDocumentName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.endsWith(".txt") || lower.endsWith(".md")
    }

    fun resolveExternalTempExtension(displayName: String?): String =
        if (displayName?.trim()?.lowercase(Locale.US)?.endsWith(".md") == true) "md" else "txt"

    /**
     * Strips path segments, control characters, and leading dots so provider-supplied
     * `_display_name` values cannot escape the library directory or create hidden files.
     */
    fun sanitizeFileName(raw: String?, fallback: String = "document.txt"): String {
        val safeFallback = fallback.ifBlank { "document.txt" }
        val input = raw?.trim().orEmpty()
        if (input.isEmpty()) return safeFallback
        val baseSegment = input.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = baseSegment.replace(INVALID_CHARS, "_").trim().trimStart('.')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return safeFallback
        val dot = cleaned.lastIndexOf('.')
        return if (dot > 0 && dot < cleaned.lastIndex) {
            val stem = cleaned.substring(0, dot).trim()
            val ext = cleaned.substring(dot + 1).trim()
            if (stem.isEmpty() || ext.isEmpty()) return safeFallback
            val extSuffix = ".$ext"
            val maxStemBytes = (MAX_FILE_NAME_BYTES - extSuffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
            val truncatedStem = truncateUtf8(stem, maxStemBytes).ifEmpty { "document" }
            truncatedStem + extSuffix
        } else {
            truncateUtf8(cleaned, MAX_FILE_NAME_BYTES).ifEmpty { safeFallback }
        }
    }

    /** Sanitizes the editable stem entered in the rename dialog (without extension). */
    fun sanitizeDocumentBaseName(raw: String, extension: String): String {
        val baseSegment = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = baseSegment.replace(INVALID_CHARS, "_").trim().trimStart('.').trimEnd('.')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return ""
        val extBytes = (if (extension.isNotEmpty()) ".$extension" else "").toByteArray(Charsets.UTF_8).size
        val maxStemBytes = (MAX_FILE_NAME_BYTES - extBytes).coerceAtLeast(1)
        return truncateUtf8(cleaned, maxStemBytes).trim()
    }

    /** Returns a canonical child [File] guaranteed to reside directly inside [directory]. */
    fun safeChildFile(directory: File, rawName: String, fallback: String = "document.txt"): File {
        val safeName = sanitizeFileName(rawName, fallback)
        val candidate = File(directory, safeName)
        val dirCanonical = directory.canonicalFile
        val candidateCanonical = candidate.canonicalFile
        if (candidateCanonical.parentFile != dirCanonical) {
            throw SecurityException("Resolved path escapes library directory")
        }
        return candidateCanonical
    }

    /** Computes a non-existing target file name inside [directory] without altering extension style. */
    fun uniqueFile(directory: File, rawName: String, fallback: String = "document.txt"): File {
        val safeName = sanitizeFileName(rawName, fallback)
        val dot = safeName.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < safeName.lastIndex
        val base = if (hasExtension) safeName.substring(0, dot) else safeName
        val extSuffix = if (hasExtension) safeName.substring(dot) else ""
        var candidate = safeChildFile(directory, safeName, fallback)
        var index = 2
        while (candidate.exists()) {
            val suffix = " ($index)$extSuffix"
            val maxBaseBytes = (MAX_FILE_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
            val truncatedBase = truncateUtf8(base, maxBaseBytes).ifEmpty { "document" }
            candidate = safeChildFile(directory, truncatedBase + suffix, fallback)
            index++
        }
        return candidate
    }

    /** Atomically reserves a unique file inside [directory] so concurrent imports cannot collide. */
    fun createUniqueFile(directory: File, rawName: String, fallback: String = "document.txt"): File {
        if (!directory.exists() && !directory.mkdirs() && !directory.exists()) {
            throw IOException("Unable to create library directory")
        }
        synchronized(UNIQUE_LOCK) {
            val safeName = sanitizeFileName(rawName, fallback)
            val dot = safeName.lastIndexOf('.')
            val hasExtension = dot > 0 && dot < safeName.lastIndex
            val base = if (hasExtension) safeName.substring(0, dot) else safeName
            val extSuffix = if (hasExtension) safeName.substring(dot) else ""
            var index = 1
            while (true) {
                val candidateName = if (index == 1) {
                    safeName
                } else {
                    val suffix = " ($index)$extSuffix"
                    val maxBaseBytes = (MAX_FILE_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
                    val truncatedBase = truncateUtf8(base, maxBaseBytes).ifEmpty { "document" }
                    truncatedBase + suffix
                }
                val candidate = safeChildFile(directory, candidateName, fallback)
                if (candidate.createNewFile()) return candidate
                index++
            }
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val out = StringBuilder()
        var used = 0
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            val charLen = Character.charCount(cp)
            val byteLen = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (used + byteLen > maxBytes) break
            out.appendCodePoint(cp)
            used += byteLen
            offset += charLen
        }
        return out.toString()
    }
}
