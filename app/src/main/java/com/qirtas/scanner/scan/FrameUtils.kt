package com.qirtas.scanner.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/**
 * Camera frame conversion for the auto-capture analyzer: ImageProxy
 * (YUV_420_888) → downscaled RGB bitmap. Handles the U/V plane
 * strides properly (pixelStride is usually 2) and applies the
 * sensor rotation, so the corners the detector sees match the
 * preview the user sees.
 */
object FrameUtils {

    /** Converts [proxy] to an RGB bitmap, longest side at most [maxSide] px. Null on failure. */
    fun imageProxyToBitmap(proxy: ImageProxy, maxSide: Int = 400): Bitmap? {
        return try {
            val yPlane = proxy.planes[0]
            val uPlane = proxy.planes[1]
            val vPlane = proxy.planes[2]
            val w = proxy.width
            val h = proxy.height
            val ySize = w * h
            val nv21 = ByteArray(ySize + w * h / 2)
            val yBuffer = yPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            var pos = 0
            if (yPixelStride == 1 && yRowStride == w) {
                yBuffer.get(nv21, 0, ySize)
                pos = ySize
            } else {
                for (row in 0 until h) {
                    for (col in 0 until w) {
                        nv21[pos++] = yBuffer.get(row * yRowStride + col * yPixelStride)
                    }
                }
            }
            val uBuffer = uPlane.buffer
            val vBuffer = vPlane.buffer
            for (row in 0 until h / 2) {
                for (col in 0 until proxy.width / 2) {
                    val uIndex = row * uPlane.rowStride + col * uPlane.pixelStride
                    val vIndex = row * vPlane.rowStride + col * vPlane.pixelStride
                    nv21[pos++] = vBuffer.get(vIndex)
                    nv21[pos++] = uBuffer.get(uIndex)
                }
            }
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, proxy.width, proxy.height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, proxy.width, proxy.height), 70, out)
            var bmp = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
                ?: return null
            val rotation = proxy.imageInfo.rotationDegrees
            if (rotation != 0) {
                val matrix = Matrix()
                matrix.postRotate(rotation.toFloat())
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                bmp.recycle()
                bmp = rotated
            }
            val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height).toFloat()
            if (scale < 1f) {
                val small = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                bmp.recycle()
                bmp = small
            }
            bmp
        } catch (e: Exception) {
            null
        }
    }
}
