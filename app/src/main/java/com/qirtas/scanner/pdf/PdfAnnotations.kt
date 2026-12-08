package com.qirtas.scanner.pdf

import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import java.io.File

/**
 * E-signature + annotations on PDFs (v1), all on-device via PdfBox-Android.
 *
 * Honest limits of PdfBox-Android 2.0.3.0 (verified against the AAR):
 * - PDAnnotationFreeText and PDAnnotationInk do NOT exist in this build,
 *   so there is no editable free-text box and no ink annotation object.
 * - What exists and is used here:
 *   (a) sticky note — a real PDAnnotationText object (readers show it,
 *       it stays editable/deletable in a PDF reader);
 *   (b) signature stamp — the signature bitmap drawn into the page
 *       content (flattened, permanent, exactly where placed);
 *   (c) freehand drawing — strokes flattened into the page content
 *       (permanent ink on the page, not a separate annotation object).
 * Like every other edit, annotations write a NEW file; the original is
 * never overwritten.
 *
 * Coordinates: PDF points, origin bottom-left. [AnnotPosition] presets
 * keep placement simple (no free drag in v1).
 */
object PdfAnnotations {

    enum class AnnotPosition {
        TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, CENTER
    }

    /** Rectangle for a box of [w] x [h] points at [position] on a page of [pageW] x [pageH]. */
    fun rectFor(position: AnnotPosition, pageW: Float, pageH: Float, w: Float, h: Float): PDRectangle {
        val margin = 36f
        val x = when (position) {
            AnnotPosition.TOP_LEFT, AnnotPosition.BOTTOM_LEFT -> margin
            AnnotPosition.TOP_RIGHT, AnnotPosition.BOTTOM_RIGHT -> pageW - margin - w
            AnnotPosition.CENTER -> (pageW - w) / 2f
        }
        val y = when (position) {
            AnnotPosition.TOP_LEFT, AnnotPosition.TOP_RIGHT -> pageH - margin - h
            AnnotPosition.BOTTOM_LEFT, AnnotPosition.BOTTOM_RIGHT -> margin
            AnnotPosition.CENTER -> (pageH - h) / 2f
        }
        return PDRectangle(x, y, w, h)
    }

    /** Adds a sticky-note annotation with [text] on [pageIndex] (0-based). */
    fun addStickyNote(file: File, pageIndex: Int, text: String, position: AnnotPosition, output: File) {
        require(text.isNotBlank()) { "note text is empty" }
        PDDocument.load(file, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = doc.getPage(pageIndex)
            val box = page.mediaBox
            val rect = rectFor(position, box.width, box.height, 24f, 24f)
            val note = PDAnnotationText()
            note.contents = text.trim()
            note.name = PDAnnotationText.NAME_NOTE
            note.rectangle = rect
            val annots = page.annotations.toMutableList()
            annots.add(note)
            page.annotations = annots
            doc.save(output)
        }
    }

    /**
     * Stamps [signature] on EVERY page of the PDF at [position]
     * (the saved-stamp flow: one load, one save — not one reload per page).
     */
    fun stampAllPages(file: File, signature: Bitmap, position: AnnotPosition, widthPt: Float, output: File) {
        PDDocument.load(file, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val image = LosslessFactory.createFromImage(doc, signature)
            val heightPt = widthPt * signature.height / signature.width.toFloat()
            for (i in 0 until doc.numberOfPages) {
                val page = doc.getPage(i)
                val box = page.mediaBox
                val rect = rectFor(position, box.width, box.height, widthPt, heightPt)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                    cs.drawImage(image, rect.lowerLeftX, rect.lowerLeftY, rect.width, rect.height)
                }
            }
            doc.save(output)
        }
    }

    /**
     * Flattens freehand [strokes] into the page content. Each stroke is a
     * list of points in IMAGE coordinates (origin top-left, as drawn over
     * the rendered page thumbnail of [imageW] x [imageH] px); they are
     * mapped onto the PDF page (origin bottom-left, points).
     */
    fun addDrawing(
        file: File,
        pageIndex: Int,
        strokes: List<List<Pair<Float, Float>>>,
        imageW: Float,
        imageH: Float,
        output: File
    ) {
        require(strokes.isNotEmpty()) { "no strokes" }
        PDDocument.load(file, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = doc.getPage(pageIndex)
            val box = page.mediaBox
            val scaleX = box.width / imageW
            val scaleY = box.height / imageH
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                cs.setStrokingColor(0, 0, 0)
                cs.setLineWidth(2f)
                for (stroke in strokes) {
                    if (stroke.size < 2) continue
                    val first = stroke.first()
                    cs.moveTo(first.first * scaleX, box.height - first.second * scaleY)
                    for (i in 1 until stroke.size) {
                        val p = stroke[i]
                        cs.lineTo(p.first * scaleX, box.height - p.second * scaleY)
                    }
                    cs.stroke()
                }
            }
            doc.save(output)
        }
    }
}
