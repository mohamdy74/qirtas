package com.qirtas.scanner.backup

import android.util.JsonWriter
import com.qirtas.scanner.data.ScannerDao
import com.qirtas.scanner.security.SafeFilePaths
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Local backup (v1): everything into ONE zip file, on-device only.
 * Layout inside the zip:
 *   manifest.json — documents (title, folder, tags, preset, dpi, pages
 *     with OCR text), pdf files, expenses, and the backup date.
 *   documents/<docId>/page<order>.jpg — the scanned page images.
 *   pdfs/<fileName> — the imported/edited PDF files.
 * No restore in v1 (recorded in DESIGN.md); the zip is a portable
 * archive the user can keep anywhere.
 */
object BackupExporter {

    data class Result(val documents: Int, val pdfs: Int, val expenses: Int)

    class MissingBackupFilesException(
        val fileCount: Int,
        fileNames: List<String>
    ) : IOException("Backup incomplete: $fileCount missing files (${fileNames.joinToString()})")

    internal fun requireNoMissingFiles(fileNames: List<String>) {
        if (fileNames.isNotEmpty()) {
            throw MissingBackupFilesException(fileNames.size, fileNames.take(5))
        }
    }

    suspend fun exportBackup(
        dao: ScannerDao,
        docsDir: File,
        pdfsDir: File,
        outFile: File
    ): Result {
        val documents = dao.allDocuments()
        val pdfs = dao.allPdfFiles()
        val expenses = dao.allExpenses()
        val pagesByDocument = documents.associate { it.id to dao.pagesOf(it.id) }

        // A backup is all-or-nothing. Never report a successful archive whose
        // manifest points to image/PDF files that were silently skipped.
        val missing = buildList {
            for ((_, pages) in pagesByDocument) {
                for (page in pages) {
                    val file = SafeFilePaths.childOf(docsDir, page.imagePath)
                    if (!file.isFile || file.length() == 0L) add(file.name)
                }
            }
            for (pdf in pdfs) {
                val file = SafeFilePaths.childOf(pdfsDir, pdf.fileName)
                if (!file.isFile || file.length() == 0L) add(file.name)
            }
        }
        requireNoMissingFiles(missing)

        val parent = outFile.absoluteFile.parentFile
            ?: throw IOException("backup output has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("cannot create backup directory")
        // Keep an existing good backup until the replacement archive is complete.
        // POSIX rename replaces the destination atomically on Android/Linux; if
        // finalization fails, the previous backup remains untouched.
        val staged = File(parent, "${outFile.name}.tmp-${System.nanoTime()}")
        try {
            ZipOutputStream(staged.outputStream().buffered()).use { zip ->
                // Stream the manifest directly into the archive.
                zip.putNextEntry(ZipEntry("manifest.json"))
                val writer = JsonWriter(OutputStreamWriter(zip, Charsets.UTF_8))
                writer.beginObject()
                writer.name("app").value("Qirtas")
                writer.name("version").value(1)
                writer.name("date").value(
                    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                        .format(java.util.Date())
                )
                writer.name("documents").beginArray()
                for (doc in documents) {
                    val tags = dao.tagsOf(doc.id).map { it.name }
                    val pages = pagesByDocument[doc.id].orEmpty()
                    writer.beginObject()
                    writer.name("id").value(doc.id)
                    writer.name("title").value(doc.title)
                    writer.name("folderId").apply {
                        if (doc.folderId == null) nullValue() else value(doc.folderId)
                    }
                    writer.name("tags").beginArray()
                    for (tag in tags) writer.value(tag)
                    writer.endArray()
                    writer.name("scanPreset").apply {
                        if (doc.scanPreset == null) nullValue() else value(doc.scanPreset)
                    }
                    writer.name("exportDpi").value(doc.exportDpi.toLong())
                    writer.name("pages").beginArray()
                    for (page in pages) {
                        writer.beginObject()
                        writer.name("order").value(page.orderIndex.toLong())
                        writer.name("file").value("documents/${doc.id}/page${page.orderIndex}.jpg")
                        writer.name("filter").value(page.filter)
                        writer.name("ocrText").value(page.ocrText)
                        writer.endObject()
                    }
                    writer.endArray()
                    writer.endObject()
                }
                writer.endArray()
                writer.name("pdfs").beginArray()
                for (pdf in pdfs) {
                    writer.beginObject()
                    writer.name("name").value(pdf.name)
                    writer.name("file").value("pdfs/${pdf.fileName}")
                    writer.name("pageCount").value(pdf.pageCount.toLong())
                    writer.endObject()
                }
                writer.endArray()
                writer.name("expenses").beginArray()
                for (expense in expenses) {
                    writer.beginObject()
                    writer.name("store").value(expense.storeName)
                    writer.name("amount").value(expense.amount)
                    writer.name("currency").value(expense.currency)
                    writer.name("date").value(expense.date)
                    writer.endObject()
                }
                writer.endArray()
                writer.endObject()
                writer.flush()
                zip.closeEntry()

                for (doc in documents) {
                    for (page in pagesByDocument[doc.id].orEmpty()) {
                        val file = SafeFilePaths.childOf(docsDir, page.imagePath)
                        zip.putNextEntry(ZipEntry("documents/${doc.id}/page${page.orderIndex}.jpg"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                for (pdf in pdfs) {
                    val file = SafeFilePaths.childOf(pdfsDir, pdf.fileName)
                    zip.putNextEntry(ZipEntry("pdfs/${pdf.fileName}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            if (!staged.renameTo(outFile)) throw IOException("cannot finalize backup archive")
        } finally {
            staged.delete()
        }
        return Result(documents.size, pdfs.size, expenses.size)
    }
}
