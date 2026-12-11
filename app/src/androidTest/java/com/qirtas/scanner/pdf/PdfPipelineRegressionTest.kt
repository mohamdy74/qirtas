package com.qirtas.scanner.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.ParcelFileDescriptor
import android.graphics.pdf.PdfRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class PdfPipelineRegressionTest {
    private fun makePdf(file: File, pages: Int) {
        val document = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f }
            for (index in 0 until pages) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawText("Qirtas ${index + 1}", 48f, 72f, paint)
                document.finishPage(page)
            }
            FileOutputStream(file).use(document::writeTo)
        } finally {
            document.close()
        }
    }

    @Test
    fun pdfExportFailsInsteadOfSilentlyDroppingAnUndecodablePage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = File(context.cacheDir, "qirtas-export-valid.jpg")
        val invalid = File(context.cacheDir, "qirtas-export-invalid.jpg")
        val output = File(context.cacheDir, "qirtas-export-must-not-exist.pdf")
        val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
            FileOutputStream(valid).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally {
            bitmap.recycle()
        }
        invalid.writeText("not an image")
        output.writeText("stale previous output")
        try {
            PdfExporter.exportPdfFromFiles(listOf(valid, invalid), output)
            throw AssertionError("export should reject the invalid second page")
        } catch (_: IOException) {
            assertFalse("failed export must not leave a stale/partial PDF", output.exists())
        } finally {
            valid.delete(); invalid.delete(); output.delete()
        }
    }

    @Test
    fun targetSizeCompressionKeepsAValidOutputAcrossItsQualityLadder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.cacheDir, "qirtas-compress-input.pdf")
        val output = File(context.cacheDir, "qirtas-compress-output.pdf")
        makePdf(input, 4)
        try {
            val size = PdfTools.compressToTargetSize(input, output, 1L, tmpDir = context.cacheDir)
            assertTrue(size > 0L)
            assertTrue(output.isFile && output.length() > 0L)
            ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer -> assertEquals(4, renderer.pageCount) }
            }
        } finally {
            input.delete(); output.delete()
        }
    }
}
