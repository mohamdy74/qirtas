package com.qirtas.scanner.ocr

import android.graphics.Bitmap

/**
 * On-device OCR contract. The concrete engine is chosen by the OCR
 * evaluation (see ../ocr-engine-evaluation.md) — Tesseract 5 or
 * RapidOCR/PaddleOCR via ONNX Runtime. Both stay offline + free + Arabic.
 *
 * Cloud engines (Google Cloud Vision / Document AI, ABBYY, Azure) are
 * excluded by the 100%-offline constraint, even though they are stronger
 * in absolute terms.
 */
interface OcrEngine {

    /**
     * Recognises text in [bitmap]. [languages] is a subset of the
     * engine's supported languages, e.g. setOf("eng", "ara").
     * Runs fully on-device; never touches the network.
     */
    fun recognize(bitmap: Bitmap, languages: Set<String> = setOf("eng", "ara")): OcrResult

    fun close()
}

data class OcrResult(
    /** Full recognised text, lines in reading order (RTL handled by the engine). */
    val text: String,
    /** Mean confidence 0..100, -1 when the engine does not report one. */
    val confidence: Float = -1f,
    /** Word-level boxes in bitmap pixels, when available. */
    val words: List<OcrWord> = emptyList()
)

data class OcrWord(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = -1f
)
