package com.qirtas.scanner.backup

import android.util.JsonWriter
import com.qirtas.scanner.data.ScannerDao
import com.qirtas.scanner.security.SafeFilePaths
import java.io.File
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

    suspend fun exportBackup(
        dao: ScannerDao,
        docsDir: File,
        pdfsDir: File,
        outFile: File
    ): Result {
        val documents = dao.allDocuments()
        val pdfs = dao.allPdfFiles()
        val expenses = dao.allExpenses()

        ZipOutputStream(outFile.outputStream().buffered()).use { zip ->
            // F17: the manifest is STREAMED with JsonWriter straight
            // into the zip — the old code built a full JSONObject, then
            // a full String, then a full ByteArray (3 in-memory copies
            // of the whole manifest, OCR text included) before writing.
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
                val pages = dao.pagesOf(doc.id)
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
            for (e in expenses) {
                writer.beginObject()
                writer.name("store").value(e.storeName)
                writer.name("amount").value(e.amount)
                writer.name("currency").value(e.currency)
                writer.name("date").value(e.date)
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
            writer.flush()
            zip.closeEntry()
            for (doc in documents) {
                for (page in dao.pagesOf(doc.id)) {
                    val file = SafeFilePaths.childOf(docsDir, page.imagePath)
                    if (!file.exists()) continue
                    zip.putNextEntry(ZipEntry("documents/${doc.id}/page${page.orderIndex}.jpg"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            for (pdf in pdfs) {
                val file = SafeFilePaths.childOf(pdfsDir, pdf.fileName)
                if (!file.exists()) continue
                zip.putNextEntry(ZipEntry("pdfs/${pdf.fileName}"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return Result(documents.size, pdfs.size, expenses.size)
    }
}
