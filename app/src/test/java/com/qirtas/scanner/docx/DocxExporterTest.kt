package com.qirtas.scanner.docx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class DocxExporterTest {

    @Test
    fun `docx is a valid zip with the expected parts and text`() {
        val tmp = File.createTempFile("qirtas-docx-test", ".docx")
        try {
            DocxExporter.exportDocx(
                listOf("Hello world\nSecond line", "Page two text"),
                tmp
            )
            ZipFile(tmp).use { zip ->
                val names = zip.entries().toList().map { it.name }
                assertTrue(names.contains("[Content_Types].xml"))
                assertTrue(names.contains("_rels/.rels"))
                assertTrue(names.contains("word/document.xml"))
                val xml = zip.getInputStream(zip.getEntry("word/document.xml"))
                    .bufferedReader().readText()
                assertTrue(xml.contains("Hello world"))
                assertTrue(xml.contains("Second line"))
                assertTrue(xml.contains("Page two text"))
                // Page break between pages.
                assertTrue(xml.contains("w:br w:type=\"page\""))
            }
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `xml special chars are escaped`() {
        val tmp = File.createTempFile("qirtas-docx-escape", ".docx")
        try {
            DocxExporter.exportDocx(listOf("5 < 6 & 7 > 3 \"quoted\""), tmp)
            ZipFile(tmp).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("word/document.xml"))
                    .bufferedReader().readText()
                assertTrue(xml.contains("5 &lt; 6 &amp; 7 &gt; 3 &quot;quoted&quot;"))
                // No raw unescaped < or & inside the text run.
                val textRun = xml.substringAfter("xml:space=\"preserve\">").substringBefore("</w:t>")
                assertEquals("5 &lt; 6 &amp; 7 &gt; 3 &quot;quoted&quot;", textRun)
            }
        } finally {
            tmp.delete()
        }
    }
}
