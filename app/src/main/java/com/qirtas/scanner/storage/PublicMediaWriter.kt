package com.qirtas.scanner.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/** Writes a complete file to MediaStore (API 29+) or app-specific external storage (API 24-28). */
object PublicMediaWriter {
    fun write(
        context: Context,
        displayName: String,
        mimeType: String,
        relativePath: String,
        collectionUri: Uri,
        writer: (OutputStream) -> Unit
    ): Boolean {
        val safeName = displayName.replace(Regex("[/\\:*?\"<>|]"), "_").trim()
            .ifBlank { "Qirtas-export" }
        if (safeName == "." || safeName == "..") return false

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val root = relativePath.substringBefore('/')
            val directoryType = when (root) {
                Environment.DIRECTORY_PICTURES -> Environment.DIRECTORY_PICTURES
                Environment.DIRECTORY_DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
                else -> Environment.DIRECTORY_DOCUMENTS
            }
            val child = relativePath.substringAfter('/', "")
            val base = context.getExternalFilesDir(directoryType) ?: File(context.filesDir, directoryType)
            val directory = if (child.isBlank()) base else File(base, child)
            if (!directory.exists() && !directory.mkdirs()) return false
            val destination = File(directory, safeName)
            val staged = File(directory, "$safeName.tmp-${System.nanoTime()}")
            return try {
                var bytesWritten = 0L
                FileOutputStream(staged).use { output ->
                    val counting = object : FilterOutputStream(output) {
                        override fun write(value: Int) {
                            out.write(value)
                            bytesWritten++
                        }
                        override fun write(buffer: ByteArray, offset: Int, length: Int) {
                            out.write(buffer, offset, length)
                            bytesWritten += length
                        }
                    }
                    writer(counting)
                    counting.flush()
                    output.fd.sync()
                }
                if (bytesWritten <= 0L || staged.length() == 0L) throw IOException("export produced no bytes")
                if (destination.exists() && !destination.delete()) throw IOException("cannot replace export")
                if (!staged.renameTo(destination)) throw IOException("cannot finalize export")
                true
            } catch (e: OutOfMemoryError) {
                false
            } catch (e: Exception) {
                false
            } finally {
                staged.delete()
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collectionUri, values) ?: return false
        return try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("cannot open export stream")
            var bytesWritten = 0L
            output.use { stream ->
                val counting = object : FilterOutputStream(stream) {
                    override fun write(value: Int) {
                        out.write(value)
                        bytesWritten++
                    }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        out.write(buffer, offset, length)
                        bytesWritten += length
                    }
                }
                writer(counting)
                counting.flush()
            }
            if (bytesWritten <= 0L) throw IOException("export produced no bytes")
            val published = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
            if (published <= 0) throw IOException("cannot publish export")
            true
        } catch (e: OutOfMemoryError) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            false
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            false
        }
    }
}
