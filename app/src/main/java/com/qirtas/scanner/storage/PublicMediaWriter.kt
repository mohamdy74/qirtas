package com.qirtas.scanner.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException

/** Writes a complete file to MediaStore (API 29+) or app-specific external storage (API 24–28). */
object PublicMediaWriter {
    fun write(
        context: Context,
        displayName: String,
        mimeType: String,
        relativePath: String,
        collectionUri: Uri,
        writer: (OutputStream) -> Unit
    ): Boolean {
        val destination = PublicMediaWriterPolicy.resolve(relativePath) ?: return false
        val safeName = PublicMediaWriterPolicy.sanitizeDisplayName(displayName)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val base = context.getExternalFilesDir(destination.directoryType)
                ?: File(context.filesDir, destination.directoryType)
            val directory = File(base, destination.childDirectory)
            if (!directory.exists() && !directory.mkdirs()) return false

            val target = File(directory, safeName)
            val staged = File(directory, ".$safeName.tmp-${System.nanoTime()}")
            var backup: File? = null
            return try {
                if (target.exists()) {
                    val backupFile = File(directory, ".$safeName.backup-${System.nanoTime()}")
                    if (!target.renameTo(backupFile)) throw IOException("cannot preserve previous export")
                    backup = backupFile
                }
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
                if (bytesWritten <= 0L || staged.length() == 0L) {
                    throw IOException("export produced no bytes")
                }
                if (!staged.renameTo(target)) throw IOException("cannot finalize export")
                backup?.delete()
                true
            } catch (e: CancellationException) {
                staged.delete()
                restoreBackup(target, backup)
                throw e
            } catch (e: OutOfMemoryError) {
                staged.delete()
                restoreBackup(target, backup)
                false
            } catch (e: Exception) {
                staged.delete()
                restoreBackup(target, backup)
                false
            } finally {
                staged.delete()
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, destination.mediaStoreRelativePath)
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
        } catch (e: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        } catch (e: OutOfMemoryError) {
            runCatching { resolver.delete(uri, null, null) }
            false
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }

    private fun restoreBackup(target: File, backup: File?) {
        if (backup?.exists() == true && !target.exists() && !backup.renameTo(target)) {
            android.util.Log.e("PublicMediaWriter", "Could not restore previous export: ${target.name}")
        }
    }
}
