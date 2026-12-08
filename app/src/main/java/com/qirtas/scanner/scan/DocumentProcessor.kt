package com.qirtas.scanner.scan

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Document geometry: edge detection + perspective warp.
 * Image filters live in [FilterPipeline] (filters-deep-scan.md spec).
 */
object DocumentProcessor {

    /**
     * Finds the document outline in a photo. Returns the four corners
     * ordered TL, TR, BR, BL — or null when no quadrilateral is found
     * (caller falls back to the full frame / manual crop).
     */
    fun detectCorners(bitmap: Bitmap): Array<Point>? {
        val src = Mat()
        val gray = Mat()
        val edges = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Utils.bitmapToMat(bitmap, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
            Imgproc.Canny(gray, edges, 75.0, 200.0)

            Imgproc.findContours(
                edges, contours, hierarchy,
                Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE
            )
            contours.sortByDescending { Imgproc.contourArea(it) }

            for (contour in contours.take(5)) {
                val contour2f = MatOfPoint2f(*contour.toArray())
                val approx = MatOfPoint2f()
                try {
                    val peri = Imgproc.arcLength(contour2f, true)
                    Imgproc.approxPolyDP(contour2f, approx, 0.02 * peri, true)
                    if (approx.rows() == 4) {
                        return orderCorners(approx.toArray())
                    }
                } finally {
                    contour2f.release()
                    approx.release()
                }
            }
            return null
        } finally {
            // Native Mat memory is never collected by the Java GC: every
            // contour element, the hierarchy, and the temp 2f Mats must
            // be released here (audit F12). Runs on the early return too.
            contours.forEach { it.release() }
            src.release(); gray.release(); edges.release(); hierarchy.release()
        }
    }

    /** Orders four points as TL, TR, BR, BL (sum/difference method). */
    fun orderCorners(pts: Array<Point>): Array<Point> {
        // TL = min sum, BR = max sum, TR = min diff, BL = max diff
        val tl = pts.minByOrNull { it.x + it.y }!!
        val br = pts.maxByOrNull { it.x + it.y }!!
        val tr = pts.minByOrNull { it.y - it.x }!!
        val bl = pts.maxByOrNull { it.y - it.x }!!
        return arrayOf(tl, tr, br, bl)
    }

    /** Warps the quadrilateral region into a flat top-down page image. */
    fun warp(bitmap: Bitmap, corners: Array<Point>): Bitmap {
        val (tl, tr, br, bl) = corners
        val widthTop = distance(tl, tr)
        val widthBottom = distance(bl, br)
        val heightLeft = distance(tl, bl)
        val heightRight = distance(tr, br)
        val width = maxOf(widthTop, widthBottom).toInt().coerceAtLeast(1)
        val height = maxOf(heightLeft, heightRight).toInt().coerceAtLeast(1)

        val src = Mat()
        val srcPts = MatOfPoint2f(*corners)
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(width.toDouble() - 1, 0.0),
            Point(width.toDouble() - 1, height.toDouble() - 1),
            Point(0.0, height.toDouble() - 1)
        )
        var transform: Mat? = null
        val warped = Mat()
        try {
            Utils.bitmapToMat(bitmap, src)
            transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
            Imgproc.warpPerspective(src, warped, transform, org.opencv.core.Size(width.toDouble(), height.toDouble()))
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(warped, out)
            return out
        } finally {
            // Audit F12: srcPts / dstPts / transform were never released.
            src.release(); srcPts.release(); dstPts.release(); warped.release()
            transform?.release()
        }
    }

    private fun distance(a: Point, b: Point): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
