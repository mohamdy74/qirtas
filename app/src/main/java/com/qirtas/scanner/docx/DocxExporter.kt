package com.qirtas.scanner.docx

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Minimal .docx writer — no dependency (no Apache POI in the APK).
 * A .docx is a zip: [Content_Types].xml + _rels/.rels +
 * word/document.xml (+ a minimal word/styles.xml). Word, LibreOffice
 * and Google Docs all open this shape. One paragraph per OCR line,
 * a page break between scanned pages. Text is XML-escaped; nothing
 * else is embedded — images are NOT in the .docx (text only, by design:
 * this export is "OCR text into a .docx file").
 */
object DocxExporter {

    /** [pages] is the OCR text of each page, in order. */
    fun exportDocx(pages: List<String>, outFile: File) {
        ZipOutputStream(outFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(CONTENT_TYPES.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write(RELS.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(buildDocument(pages).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/styles.xml"))
            zip.write(STYLES.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    private fun buildDocument(pages: List<String>): String {
        val body = StringBuilder()
        pages.forEachIndexed { pageIndex, text ->
            if (pageIndex > 0) body.append(PAGE_BREAK)
            val lines = text.split("\n")
            if (lines.all { it.isBlank() }) {
                body.append("<w:p><w:r><w:t xml:space=\"preserve\"></w:t></w:r></w:p>")
            } else {
                for (line in lines) {
                    body.append("<w:p><w:r><w:t xml:space=\"preserve\">")
                    body.append(escape(line))
                    body.append("</w:t></w:r></w:p>")
                }
            }
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body>$body</w:body></w:document>"
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private const val PAGE_BREAK =
        "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"

    private const val CONTENT_TYPES =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
            "</Types>"

    private const val RELS =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"

    private const val STYLES =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\">" +
            "<w:name w:val=\"Normal\"/>" +
            "<w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\"/>" +
            "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr>" +
            "</w:style></w:styles>"
}
