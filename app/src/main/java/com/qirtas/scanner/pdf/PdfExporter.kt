package com.qirtas.scanner.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Watermark-free PDF export, all on-device.
 *
 * Two variants:
 * - Plain PDF: one page image per PDF page.
 * - Searchable PDF: the same, plus an invisible text layer carrying the OCR
 *   text so the PDF is searchable. Alignment is approximate (whole-page text
 *   drawn transparently over the image region); it makes the document
 *   findable by search, it is not a per-word layout.
 */
object PdfExporter {

    private const val PAGE_WIDTH_PT = 595  // A4 @ 72dpi
    private const val PAGE_HEIGHT_PT = 842

    /**
     * Page size comes from the bitmap at the given DPI: widthPt =
     * pixels * 72 / dpi. A 1240x1754 scan at 150 DPI is exactly A4
     * (595x842pt); the same pixels at 200 DPI make a smaller, sharper
     * page. The image fills its page (no letterbox — the page aspect
     * follows the scan). Dimensions are clamped to [72, 2000]pt.
     */
    /**
     * Streaming PDF export (large-files study, rec 2/11 + the known
     * violation it fixed): decodes ONE page image at a time from
     * [pageFiles], draws it, recycles it — at most
     * [MemoryLimits.MAX_FULL_RES_BITMAPS_IN_MEMORY] bitmaps are ever
     * alive, and in practice exactly one. The old list-based API held
     * every page bitmap in memory at once (a 200-page export would OOM
     * exactly like the stress test's badpath mode); it was deleted.
     * [onProgress] is called after each page (return false to cancel).
     */
    // Bounded image decode (maxSide 3000, halved on OOM): an unbounded
    // BitmapFactory.decodeFile here OOMs on very large scans.
    private fun decodeBounded(file: File, maxSide: Int = 3000): Bitmap? {
        var attemptMaxSide = maxSide
        while (true) {
            try {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
                val srcWidth = bounds.outWidth
                val srcHeight = bounds.outHeight
                if (srcWidth <= 0 || srcHeight <= 0) return null
                var inSampleSize = 1
                while (maxOf(srcWidth, srcHeight) / inSampleSize > attemptMaxSide) {
                    inSampleSize *= 2
                }
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = inSampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                return android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (e: OutOfMemoryError) {
                attemptMaxSide /= 2
                if (attemptMaxSide < 256) return null
            } catch (e: Exception) {
                return null
            }
        }
    }

    fun exportPdfFromFiles(
        pageFiles: List<File>,
        outFile: File,
        ocrTexts: List<String>? = null,
        dpi: Int = 150,
        onProgress: com.qirtas.scanner.pdf.ProgressListener? = null
    ) {
        require(pageFiles.isNotEmpty()) { "cannot export an empty document" }
        val parent = outFile.absoluteFile.parentFile
            ?: throw IOException("PDF output has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("cannot create PDF output directory")
        }
        // This is a working file, not the user's final destination. Remove
        // any stale result before rendering so a failed export cannot be
        // mistaken for a successful export from an earlier attempt.
        if (outFile.exists() && !outFile.delete()) {
            throw IOException("cannot remove stale PDF output")
        }
        val tempFile = File(parent, "${outFile.name}.tmp-${System.nanoTime()}")
        val document = PdfDocument()
        try {
            pageFiles.forEachIndexed { index, file ->
                val bitmap = decodeBounded(file)
                    ?: throw IOException("cannot decode page ${index + 1}: ${file.name}")
                try {
                    val wPt = (bitmap.width * 72f / dpi).coerceIn(72f, 2000f).toInt()
                    val hPt = (bitmap.height * 72f / dpi).coerceIn(72f, 2000f).toInt()
                    val pageInfo = PdfDocument.PageInfo.Builder(wPt, hPt, index + 1).create()
                    val page = document.startPage(pageInfo)
                    drawPageImage(page.canvas, bitmap, wPt, hPt)
                    if (ocrTexts != null && index < ocrTexts.size) {
                        drawInvisibleText(page.canvas, ocrTexts[index], wPt, hPt)
                    }
                    document.finishPage(page)
                } finally {
                    bitmap.recycle()
                }
                if (onProgress?.invoke(index + 1, pageFiles.size) == false) {
                    throw OperationCancelledException()
                }
            }
            FileOutputStream(tempFile).use { stream ->
                document.writeTo(stream)
                stream.fd.sync()
            }
            if (!tempFile.renameTo(outFile)) {
                throw IOException("cannot finalize PDF output")
            }
        } finally {
            document.close()
            tempFile.delete()
        }
    }

    private fun drawPageImage(canvas: Canvas, bitmap: Bitmap, pageW: Int, pageH: Int) {
        val scale = minOf(
            pageW.toFloat() / bitmap.width,
            pageH.toFloat() / bitmap.height
        )
        val w = (bitmap.width * scale).toInt()
        val h = (bitmap.height * scale).toInt()
        val left = (pageW - w) / 2
        val top = (pageH - h) / 2
        // OOM fix (2026-12-09): draw scaled straight onto the canvas.
        // The old code allocated a second bitmap with
        // createScaledBitmap next to the decoded full-res one, so every
        // export page peaked at full-res + scaled copy. Canvas scales
        // with the same bilinear filtering; the output PDF is identical.
        canvas.drawBitmap(
            bitmap, null,
            android.graphics.Rect(left, top, left + w, top + h), null
        )
    }

    private fun drawInvisibleText(canvas: Canvas, text: String, pageW: Int, pageH: Int) {
        if (text.isBlank()) return
        val paint = Paint().apply {
            color = Color.TRANSPARENT
            textSize = 10f
            alpha = 0
        }
        // Transparent text over the page: searchable, invisible.
        val lines = text.split("\n")
        var y = 20f
        for (line in lines) {
            if (y > pageH - 10) break
            canvas.drawText(line, 10f, y, paint)
            y += 12f
        }
    }
}
