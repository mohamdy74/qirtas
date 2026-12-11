package com.qirtas.scanner.storage

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException

/** API-safe export writer: public MediaStore on Android 10+, app-specific storage on 7–9. */
object MediaStoreCompat {
    fun save(context: Context, displayName: String, mimeType: String, relativePath: String, write: (OutputStream) -> Unit): Boolean {
        if (displayName.isBlank() || File(displayName).name != displayName) return false
        val path = normalizeRelativePath(relativePath) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveScoped(context, displayName, mimeType, path, write)
        } else {
            saveLegacy(context, displayName, mimeType, path, write)
        }
    }

    fun displayLocation(context: Context, relativePath: String, displayName: String): String {
        val path = normalizeRelativePath(relativePath) ?: return displayName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return "$path/$displayName"
        val type = if (path.startsWith("Pictures/")) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val base = context.getExternalFilesDir(type) ?: File(context.filesDir, type)
        return File(File(base, path.substringAfter('/')), displayName).absolutePath
    }

    internal fun isSupportedRelativePathForTest(path: String): Boolean = normalizeRelativePath(path) != null

    private fun saveScoped(context: Context, name: String, mime: String, path: String, write: (OutputStream) -> Unit): Boolean {
        val collection = if (mime.startsWith("image/", true)) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: return false
        return try {
            val output = context.contentResolver.openOutputStream(uri) ?: throw IOException("No output stream")
            output.use(write)
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (context.contentResolver.update(uri, publish, null, null) <= 0) throw IOException("Publish failed")
            true
        } catch (e: CancellationException) {
            context.contentResolver.delete(uri, null, null)
            throw e
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null)
            false
        }
    }

    private fun saveLegacy(context: Context, name: String, mime: String, path: String, write: (OutputStream) -> Unit): Boolean {
        val type = if (path.startsWith("Pictures/")) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val base = context.getExternalFilesDir(type) ?: File(context.filesDir, type)
        val directory = File(base, path.substringAfter('/'))
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return false
        val target = uniqueTarget(directory, name)
        val temporary = try { File.createTempFile(".qirtas-", ".tmp", directory) } catch (_: Exception) { return false }
        return try {
            java.io.FileOutputStream(temporary).use { output ->
                write(output)
                output.flush()
                output.fd.sync()
            }
            if (target.exists() || !temporary.renameTo(target)) throw IOException("Finalize failed")
            true
        } catch (e: CancellationException) {
            temporary.delete()
            throw e
        } catch (e: Exception) {
            temporary.delete()
            false
        }
    }

    private fun uniqueTarget(directory: File, name: String): File {
        var target = File(directory, name)
        var index = 1
        val extension = target.extension
        val base = target.nameWithoutExtension
        while (target.exists()) {
            val candidate = if (extension.isBlank()) "$base ($index)" else "$base ($index).$extension"
            target = File(directory, candidate)
            index++
        }
        return target
    }

    private fun normalizeRelativePath(path: String): String? {
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.size != 2 || segments[1] != "Qirtas" ||
            (segments[0] != "Download" && segments[0] != "Pictures") ||
            segments.any { it == "." || it == ".." || '\\' in it }
        ) return null
        return segments.joinToString("/")
    }
}
