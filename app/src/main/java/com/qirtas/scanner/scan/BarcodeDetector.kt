package com.qirtas.scanner.scan

import android.graphics.Bitmap
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader

/**
 * QR/barcode detection (v1 batch 3): ZXing core, pure Java, fully
 * offline — no Play services, no download. Detects QR, Data Matrix,
 * Aztec, PDF417, Code 128/39, EAN-13/8, UPC-A in scanned pages.
 * Callers decide what a result means: http(s) text opens in the
 * browser, anything else is copied to the clipboard.
 */
object BarcodeDetector {

    data class Code(
        val format: String,
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    fun detect(bitmap: Bitmap): List<Code> {
        val soft = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return emptyList()
        return try {
            val pixels = IntArray(soft.width * soft.height)
            soft.getPixels(pixels, 0, soft.width, 0, 0, soft.width, soft.height)
            val source = RGBLuminanceSource(soft.width, soft.height, pixels)
            val binary = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    com.google.zxing.BarcodeFormat.QR_CODE,
                    com.google.zxing.BarcodeFormat.DATA_MATRIX,
                    com.google.zxing.BarcodeFormat.AZTEC,
                    com.google.zxing.BarcodeFormat.PDF_417,
                    com.google.zxing.BarcodeFormat.CODE_128,
                    com.google.zxing.BarcodeFormat.CODE_39,
                    com.google.zxing.BarcodeFormat.EAN_13,
                    com.google.zxing.BarcodeFormat.EAN_8,
                    com.google.zxing.BarcodeFormat.UPC_A
                )
            )
            val results = try {
                GenericMultipleBarcodeReader(MultiFormatReader()).decodeMultiple(binary, hints)
            } catch (e: NotFoundException) {
                emptyArray()
            }
            results.mapNotNull { r ->
                val text = r.text ?: return@mapNotNull null
                val points = r.resultPoints
                if (points.isNullOrEmpty()) {
                    Code(r.barcodeFormat.name, text, 0, 0, soft.width, soft.height)
                } else {
                    val xs = points.map { it.x }
                    val ys = points.map { it.y }
                    Code(
                        r.barcodeFormat.name, text,
                        xs.minOrNull()?.toInt() ?: 0,
                        ys.minOrNull()?.toInt() ?: 0,
                        xs.maxOrNull()?.toInt() ?: soft.width,
                        ys.maxOrNull()?.toInt() ?: soft.height
                    )
                }
            }
        } catch (e: Exception) {
            emptyList()
        } finally {
            if (soft !== bitmap) soft.recycle()
        }
    }
}
