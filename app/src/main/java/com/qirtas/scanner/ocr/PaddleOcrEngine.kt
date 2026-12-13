package com.qirtas.scanner.ocr

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * PRIMARY OCR engine: PaddleOCR PP-OCRv5 (mobile) on ONNX Runtime.
 *
 * Evidence (ocr-engine-evaluation.md): best deployable offline Arabic
 * (CER 9.7% vs Tesseract 16.1% on the same fixture) and best phone-photo
 * robustness (82% vs 58% char accuracy on photographed receipts).
 *
 * Pipeline: det (DBNet) → box extraction (OpenCV contours on the
 * probability map) → per-line rec (CTC) → bidi reorder for Arabic →
 * lines assembled in reading order.
 *
 * Models (assets/, Apache-2.0, pinned v5 — v6's default multilingual
 * recognizer does NOT include Arabic):
 *   PP-OCRv5_mobile_det.onnx, en_PP-OCRv5_mobile_rec.onnx,
 *   arabic_PP-OCRv5_mobile_rec.onnx, plus en_dict.txt / arabic_dict.txt
 *   (CTC character dictionaries).
 *
 * Mandatory caveat: the CTC recognizer emits Arabic in VISUAL (drawn)
 * order. [BidiReorder] converts it back to logical order. This step MUST
 * be validated on real mixed Arabic/Latin samples (see the desktop A/B
 * test plan in tech-plan.md §4) — if it is wrong, Arabic output reads
 * reversed and CER explodes.
 */
class PaddleOcrEngine(context: Context) : OcrEngine {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val detSession: OrtSession
    private val enRecSession: OrtSession
    private val arRecSession: OrtSession
    private val enDict: List<String>
    private val arDict: List<String>

    init {
        val assets = context.assets
        // Canonical upstream filenames (OllmOne/PP-OCRv5, lowercase).
        detSession = env.createSession(assets.open("ocr/pp-ocrv5_mobile_det.onnx").readBytes())
        enRecSession = env.createSession(assets.open("ocr/en_pp-ocrv5_mobile_rec.onnx").readBytes())
        arRecSession = env.createSession(assets.open("ocr/arabic_pp-ocrv5_mobile_rec.onnx").readBytes())
        enDict = assets.open("ocr/ppocrv5_en_dict.txt").bufferedReader().readLines()
        arDict = assets.open("ocr/ppocrv5_arabic_dict.txt").bufferedReader().readLines()
    }

    override fun recognize(bitmap: Bitmap, languages: Set<String>): OcrResult {
        val boxes = detectBoxes(bitmap)
        if (boxes.isEmpty()) return OcrResult("")
        val lines = boxes.map { box ->
            val crop = cropBox(bitmap, box)
            try {
                val (text, conf) = recognizeLine(crop, languages)
                OcrLine(text, conf, box)
            } finally {
                // crop shares the source bitmap's pixels (refcounted) —
                // recycling it frees this view without touching `bitmap`.
                if (crop !== bitmap && !crop.isRecycled) crop.recycle()
            }
        }.sortedWith(compareBy({ it.boxCenterY() }, { it.boxMinX() }))

        val text = lines.joinToString("\n") { it.text }
        val words = lines.flatMap { line ->
            // Word boxes are approximated by splitting the line box evenly
            // across its words; exact per-word boxes need the rec model's
            // per-character positions, which CTC does not provide.
            val parts = line.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.isEmpty()) return@flatMap emptyList()
            val (x0, y0, x1, y1) = line.box
            val w = (x1 - x0) / parts.size
            parts.mapIndexed { i, word ->
                OcrWord(word, x0 + i * w, y0, x0 + (i + 1) * w, y1, line.confidence)
            }
        }
        val meanConf = if (lines.isNotEmpty()) lines.map { it.confidence }.average().toFloat() * 100 else -1f
        return OcrResult(text, meanConf, words)
    }

    override fun close() {
        detSession.close(); enRecSession.close(); arRecSession.close()
    }

    // ---- Detection (DBNet) ----

    /** Returns detected text boxes as (x0, y0, x1, y1) in bitmap pixels. */
    private fun detectBoxes(bitmap: Bitmap): List<IntArray> {
        val maxSide = 960
        val scale = min(1.0f, maxSide.toFloat() / max(bitmap.width, bitmap.height))
        val w = ((bitmap.width * scale).toInt() / 32 * 32).coerceAtLeast(32)
        val h = ((bitmap.height * scale).toInt() / 32 * 32).coerceAtLeast(32)
        val resized = Bitmap.createScaledBitmap(bitmap, w, h, true)
        // Threshold + dilate + contours (OpenCV) -> boxes.
        // One bulk put: per-pixel put() is a JNI call each (~1M calls).
        val prob = Mat(h, w, CvType.CV_32F)
        val binary = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            val input = bitmapToNchw(resized, w, h)

            val probMap = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { inputTensor ->
                detSession.run(mapOf(detSession.inputNames.first() to inputTensor)).use { output ->
                    (output[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                }
            }

            val flat = FloatArray(h * w) { i -> probMap[i / w][i % w] }
            prob.put(0, 0, flat)
            Imgproc.threshold(prob, binary, 0.3, 255.0, Imgproc.THRESH_BINARY)
            binary.convertTo(binary, CvType.CV_8U)
            Imgproc.dilate(binary, binary, kernel)
            Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
            val boxes = mutableListOf<IntArray>()
            for (contour in contours) {
                val rect = Imgproc.boundingRect(contour)
                if (rect.width < 8 || rect.height < 8) continue
                val inv = 1.0f / scale
                boxes.add(intArrayOf((rect.x * inv).toInt(), (rect.y * inv).toInt(), ((rect.x + rect.width) * inv).toInt(), ((rect.y + rect.height) * inv).toInt()))
            }
            return boxes
        } finally {
            // Audit F12: every contour element + the hierarchy Mat leaked,
            // and the resized bitmap was never recycled.
            contours.forEach { it.release() }
            prob.release(); binary.release(); kernel.release(); hierarchy.release()
            if (resized !== bitmap && !resized.isRecycled) resized.recycle()
        }
    }

    // ---- Recognition (CTC) ----

    private fun recognizeLine(crop: Bitmap, languages: Set<String>): Pair<String, Float> {
        val useArabic = languages.contains("ara")
        val useEnglish = languages.contains("eng")
        val candidates = mutableListOf<Pair<String, Float>>()
        if (useEnglish) candidates.add(runRec(crop, enRecSession, enDict, isArabic = false))
        if (useArabic) candidates.add(runRec(crop, arRecSession, arDict, isArabic = true))
        if (candidates.isEmpty()) return "" to 0f
        // Auto: pick the higher-confidence result. For a single requested
        // language there is only one candidate.
        return candidates.maxByOrNull { it.second } ?: ("" to 0f)
    }

    private fun runRec(crop: Bitmap, session: OrtSession, dict: List<String>, isArabic: Boolean): Pair<String, Float> {
        // Rec models are trained on height-48 crops; split very wide lines
        // (recognizers silently drop words on crops wider than ~8x height).
        val targetH = 48
        val aspect = crop.width.toFloat() / crop.height
        val targetW = (targetH * aspect).toInt().coerceIn(48, 320)
        val resized = Bitmap.createScaledBitmap(crop, targetW, targetH, true)
        try {
            val input = bitmapToNchw(resized, targetW, targetH)
            val logits = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, targetH.toLong(), targetW.toLong())).use { inputTensor ->
                session.run(mapOf(session.inputNames.first() to inputTensor)).use { output ->
                    output[0].value as Array<Array<FloatArray>>
                }
            }
            val (text, conf) = ctcDecode(logits[0], dict)
            val ordered = if (isArabic) BidiReorder.visualToLogical(text) else text
            return ordered to conf
        } finally {
            if (resized !== crop && !resized.isRecycled) resized.recycle()
        }
    }

    /** Greedy CTC decode: argmax per timestep, collapse repeats, drop blank (0). */
    private fun ctcDecode(logits: Array<FloatArray>, dict: List<String>): Pair<String, Float> {
        val sb = StringBuilder()
        var prev = -1
        var confSum = 0f
        var confCount = 0
        for (step in logits) {
            var best = 0
            var bestVal = step[0]
            for (i in 1 until step.size) if (step[i] > bestVal) { bestVal = step[i]; best = i }
            if (best != 0 && best != prev) {
                if (best - 1 < dict.size) sb.append(dict[best - 1])
                var expSum = 0.0
                for (v in step) expSum += kotlin.math.exp((v - bestVal).toDouble())
                confSum += (1.0 / expSum).toFloat()
                confCount++
            }
            prev = best
        }
        val conf = if (confCount > 0) confSum / confCount else 0f
        return sb.toString() to conf
    }

    // ---- Helpers ----

    /** Bitmap -> NCHW float tensor with PaddleOCR mean/std normalization. */
    private fun bitmapToNchw(bitmap: Bitmap, w: Int, h: Int): FloatBuffer {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val buf = FloatBuffer.allocate(3 * w * h)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (c in 0..2) {
            for (i in pixels.indices) {
                val shift = 16 - 8 * c
                val v = ((pixels[i] shr shift) and 0xFF) / 255f
                buf.put((v - mean[c]) / std[c])
            }
        }
        buf.rewind()
        return buf
    }

    private fun cropBox(bitmap: Bitmap, box: IntArray): Bitmap {
        val (x0, y0, x1, y1) = box
        val l = x0.coerceIn(0, bitmap.width - 1)
        val t = y0.coerceIn(0, bitmap.height - 1)
        val r = x1.coerceIn(l + 1, bitmap.width)
        val b = y1.coerceIn(t + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, l, t, r - l, b - t)
    }

    private data class OcrLine(val text: String, val confidence: Float, val box: IntArray) {
        fun boxCenterY(): Int = (box[1] + box[3]) / 2
        fun boxMinX(): Int = box[0]
    }
}

/**
 * Converts PaddleOCR's visual-order Arabic output back to logical order.
 *
 * Uses ICU Bidi (android.icu.text.Bidi): build the bidi object over the
 * visual string with an RTL base direction, take the visual map
 * (visual position -> logical position) and place each character at its
 * logical position. Pure-Arabic lines (no Latin/digits) are just the
 * reverse of logical order, so they take the fast path.
 *
 * MUST be validated on real mixed Arabic/Latin samples — see tech-plan §4.
 */
object BidiReorder {
    fun visualToLogical(visual: String): String {
        if (visual.isEmpty()) return visual
        val hasArabic = visual.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }
        if (!hasArabic) return visual

        return try {
            val bidi = android.icu.text.Bidi(visual, android.icu.text.Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT)
            // android.icu Bidi.getVisualMap() takes no args and returns the map.
            val visualMap = bidi.visualMap
            val logical = CharArray(visual.length)
            for (i in visual.indices) {
                val logicalPos = visualMap[i]
                if (logicalPos in logical.indices) logical[logicalPos] = visual[i]
            }
            String(logical)
        } catch (e: Exception) {
            // Never fail OCR on a reorder error — return the raw string.
            visual
        }
    }
}
