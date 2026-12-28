package mini.read

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/** Read-only ContentProvider exposing extracted EPUB illustrations without adding androidx.core. */
class EpubImageProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = mimeTypeFor(uri.lastPathSegment.orEmpty())

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = resolveFile(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = arrayOfNulls<Any>(cols.size)
        for (i in cols.indices) {
            row[i] = when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("EpubImageProvider is read-only")
        val file = resolveFile(uri) ?: throw FileNotFoundException("Illustration not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read-only provider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only provider")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only provider")

    private fun resolveFile(uri: Uri): File? {
        val ctx = context ?: return null
        val segment = uri.lastPathSegment ?: return null
        if (segment.isEmpty() || segment == "." || segment == ".." ||
            segment.contains('/') || segment.contains('\\') || segment.contains('\u0000')
        ) return null
        val dir = imageCacheDir(ctx).canonicalFile
        val candidate = File(dir, segment).canonicalFile
        if (candidate.parentFile != dir || !candidate.isFile) return null
        return candidate
    }

    companion object {
        const val IMAGE_CACHE_DIR = "epub_images"

        fun imageCacheDir(context: Context): File = File(context.cacheDir, IMAGE_CACHE_DIR)

        fun authority(context: Context): String = "${context.packageName}.epubimages"

        fun uriFor(context: Context, file: File): Uri = Uri.Builder()
            .scheme("content")
            .authority(authority(context))
            .appendPath(file.name)
            .build()

        fun mimeTypeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            else -> "image/*"
        }
    }
}
