package com.qirtas.scanner.pdf

import android.app.Application
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qirtas.scanner.data.DatabaseProvider
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.ui.PdfViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class PdfRenderer500PageTest {
    /**
     * Exercises sequential 500-page rendering and cache pressure using synthetic text pages.
     * This does not measure fast UI scrolling or real scanned-page rendering.
     */
    @Test(timeout = 180_000)
    fun rendersAndCachesAll500PagesThroughTheRealPdfViewModel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as Application
        val pdfDir = File(app.filesDir, "pdfs").apply { mkdirs() }
        val file = File(pdfDir, "thumbnail-stress-${System.nanoTime()}.pdf")
        val document = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }
            for (index in 0 until 500) {
                val info = PdfDocument.PageInfo.Builder(612, 792, index + 1).create()
                val page = document.startPage(info)
                page.canvas.drawText("Qirtas page ${index + 1}", 48f, 72f, paint)
                document.finishPage(page)
            }
            FileOutputStream(file).use(document::writeTo)
        } finally {
            document.close()
        }

        val dao = DatabaseProvider.get(app).dao()
        val store = ViewModelStore()
        var pdfId = 0L
        var thumbnailDirectory: File? = null
        try {
            val insertedId = runBlocking(Dispatchers.IO) {
                dao.insertPdfFile(
                    PdfFile(
                        name = "500-page thumbnail stress",
                        fileName = file.name,
                        pageCount = 500,
                        sizeBytes = file.length(),
                        sortOrder = System.currentTimeMillis()
                    )
                )
            }
            pdfId = insertedId
            val record = PdfFile(
                id = insertedId,
                name = "500-page thumbnail stress",
                fileName = file.name,
                pageCount = 500,
                sizeBytes = file.length(),
                sortOrder = System.currentTimeMillis()
            )
            val factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    @Suppress("UNCHECKED_CAST")
                    return PdfViewModel(app) as T
                }
            }
            val viewModel = ViewModelProvider(store, factory)[PdfViewModel::class.java]
            thumbnailDirectory = File(app.cacheDir, "thumbs/${insertedId}_${file.lastModified()}")

            runBlocking(Dispatchers.IO) {
                for (pageIndex in 0 until 500) {
                    val bitmap = viewModel.renderThumbnail(record, pageIndex)
                        ?: throw AssertionError("thumbnail missing for page $pageIndex")
                    assertTrue("thumbnail too large for page $pageIndex", bitmap.width <= 400 && bitmap.height <= 400)
                    assertTrue("thumbnail recycled for page $pageIndex", !bitmap.isRecycled)
                }
                // Revisit an early page after the LRU has been pressured by 500 pages.
                val firstPageAgain = viewModel.renderThumbnail(record, 0)
                    ?: throw AssertionError("first-page thumbnail missing after LRU pressure")
                assertTrue(!firstPageAgain.isRecycled)
            }

            assertEquals(500, thumbnailDirectory?.listFiles()?.count { it.isFile } ?: 0)
        } finally {
            store.clear()
            runBlocking(Dispatchers.IO) {
                if (pdfId > 0L) dao.deletePdfFile(pdfId)
            }
            thumbnailDirectory?.deleteRecursively()
            file.delete()
        }
    }
}
