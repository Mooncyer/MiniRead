package mini.read

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

internal enum class ExternalDeleteCapability {
    /** Deletion is explicitly advertised and permitted via SAF DocumentsContract. */
    SAF_DELETE,
    /** MediaStore item may be deleted directly or via system consent (API 29 RecoverableSecurityException). */
    MEDIA_STORE,
    /** Writable, non-private, authority-less file:// URI. */
    DIRECT_FILE,
    /** Source app granted read-only access or provider does not support deletion. */
    UNSUPPORTED_READ_ONLY,
    /** Unsafe URI (e.g. file:// with authority or pointing into app private directories). */
    UNSAFE,
}

internal object ExternalUriSupport {
    private fun isExternalMediaIdPath(path: String): Boolean {
        if (!path.startsWith("/external/")) return false
        var pos = 10
        val nextSlash = path.indexOf('/', pos)
        if (nextSlash <= pos) return false
        val bucket = path.substring(pos, nextSlash)
        if (bucket != "downloads" && bucket != "file" && bucket != "images" && bucket != "video" && bucket != "audio") {
            return false
        }
        pos = nextSlash + 1
        if (path.startsWith("media/", pos)) pos += 6
        if (pos >= path.length) return false
        for (i in pos until path.length) {
            if (path[i] !in '0'..'9') return false
        }
        return true
    }

    fun isSafeFileUri(uri: Uri, privateDirs: List<File>): Boolean {
        if (!"file".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.authority.isNullOrEmpty()) return false
        val path = uri.path ?: return false
        return try {
            val target = File(path).canonicalFile
            privateDirs.none { dir ->
                val root = dir.canonicalFile
                target == root || target.path.startsWith(root.path + File.separator)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isExternalMediaIdUri(uri: Uri): Boolean {
        if (!"content".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.authority != MediaStore.AUTHORITY) return false
        val path = uri.path ?: return false
        return isExternalMediaIdPath(path)
    }

    fun isSafeIncomingUri(uri: Uri, privateDirs: List<File>): Boolean = when (uri.scheme?.lowercase()) {
        "content" -> true
        "file" -> isSafeFileUri(uri, privateDirs)
        else -> false
    }

    fun evaluateDeleteCapability(
        context: Context,
        uri: Uri,
        privateDirs: List<File>,
    ): ExternalDeleteCapability {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "file") {
            if (!isSafeFileUri(uri, privateDirs)) return ExternalDeleteCapability.UNSAFE
            val file = uri.path?.let(::File) ?: return ExternalDeleteCapability.UNSAFE
            val canManageAll = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
            val canWriteLegacy = Build.VERSION.SDK_INT < 30 &&
                context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            return if ((canManageAll || canWriteLegacy) && file.parentFile?.canWrite() == true) {
                ExternalDeleteCapability.DIRECT_FILE
            } else {
                ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
            }
        }
        if (scheme != "content") return ExternalDeleteCapability.UNSAFE

        if (isExternalMediaIdUri(uri)) {
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
                return ExternalDeleteCapability.MEDIA_STORE
            }
            if (Build.VERSION.SDK_INT <= 28 &&
                context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            ) {
                return ExternalDeleteCapability.MEDIA_STORE
            }
            // Non-owned MediaStore documents on API 29+ typically cannot be deleted without All Files Access.
            return if (isOwnedMediaStoreItem(context.contentResolver, uri, context.packageName)) {
                ExternalDeleteCapability.MEDIA_STORE
            } else {
                ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
            }
        }

        val hasWriteGrant = context.checkUriPermission(
            uri,
            Process.myPid(),
            Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED ||
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

        if (DocumentsContract.isDocumentUri(context, uri)) {
            val supportsDelete = queryDocumentSupportsDelete(context.contentResolver, uri)
            return if (supportsDelete && hasWriteGrant) {
                ExternalDeleteCapability.SAF_DELETE
            } else {
                ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
            }
        }

        return ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
    }

    fun deleteExternalUri(
        context: Context,
        uri: Uri,
        privateDirs: List<File>,
    ): Boolean {
        return when (evaluateDeleteCapability(context, uri, privateDirs)) {
            ExternalDeleteCapability.SAF_DELETE -> try {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } catch (_: Exception) {
                false
            }
            ExternalDeleteCapability.MEDIA_STORE -> try {
                context.contentResolver.delete(uri, null, null) > 0
            } catch (_: Exception) {
                false
            }
            ExternalDeleteCapability.DIRECT_FILE -> try {
                val path = uri.path ?: return false
                File(path).delete()
            } catch (_: Exception) {
                false
            }
            ExternalDeleteCapability.UNSUPPORTED_READ_ONLY, ExternalDeleteCapability.UNSAFE -> false
        }
    }

    private fun isOwnedMediaStoreItem(resolver: ContentResolver, uri: Uri, packageName: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val owner = cursor.getString(0)
                    !owner.isNullOrEmpty() && owner == packageName
                } else false
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun queryDocumentSupportsDelete(resolver: ContentResolver, uri: Uri): Boolean = try {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return@use false
            (cursor.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
        } ?: false
    } catch (_: Exception) {
        false
    }
}
