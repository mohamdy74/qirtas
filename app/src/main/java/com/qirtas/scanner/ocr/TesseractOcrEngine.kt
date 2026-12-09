package com.qirtas.scanner.ocr

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream

/**
 * FALLBACK / SECOND OCR engine: Tesseract 5 via Tesseract4Android 4.9.0
 * (Tesseract 5.5.1 + Leptonica 1.85).
 *
 * Evidence (ocr-engine-evaluation.md): best on clean flat English scans
 * (97–99% char accuracy); Arabic is usable but second-best (CER 16.1%
 * vs PaddleOCR 9.7% on the same fixture). Simplest integration and
 * smallest footprint (~20–25 MB total).
 *
 * Hard rule from the evaluation: never run `ara+eng` together — it costs
 * ~11 pts of Arabic accuracy. This engine runs one language at a time;
 * when both are requested it runs each and returns the higher-confidence
 * result.
 *
 * `tessdata/` (eng.traineddata fast, ara.traineddata best) ships in
 * assets/ and is copied to app-private storage on first use.
 * `osd.traineddata` is bundled for the auto-rotate orientation pass.
 */
class TesseractOcrEngine(context: Context) : OcrEngine {

    private val tessDataDir: File = File(context.filesDir, "tessdata").apply { mkdirs() }

    /**
     * CamScanner architecture study, pattern 7 — managed model
     * sessions: one TessBaseAPI per language, initialized lazily once
     * and reused across calls, instead of `api.init()` on every page
     * (the old code re-loaded the traineddata for every single page).
     * Separate instances also stop the OSD pass (PSM_OSD_ONLY) from
     * leaking its page-seg mode into the next recognition call.
     * All callers are serialized by the ViewModel's tesseractMutex;
     * the map itself is synchronized as a belt-and-braces guard.
     * Instances are released in [close()]. Memory note: eng + ara +
     * osd resident is roughly ~60 MB native at worst (ara best is the
     * big one) — acceptable on a 2 GB phone, and lazy creation means
     * an instance only exists after its first real use.
     */
    private val apis = mutableMapOf<String, TessBaseAPI>()

    private fun apiFor(lang: String): TessBaseAPI? = synchronized(apis) {
        apis[lang]?.let { return it }
        val api = TessBaseAPI()
        if (!api.init(tessDataDir.parent, lang)) {
            api.recycle()
            return null
        }
        apis[lang] = api
        api
    }

    init {
        copyTrainedData(context, "eng.traineddata")
        copyTrainedData(context, "ara.traineddata")
        copyTrainedData(context, "osd.traineddata")
    }

    private fun copyTrainedData(context: Context, name: String) {
        val out = File(tessDataDir, name)
        if (out.exists()) return
        context.assets.open("tessdata/$name").use { input ->
            FileOutputStream(out).use { output -> input.copyTo(output) }
        }
    }

    override fun recognize(bitmap: Bitmap, languages: Set<String>): OcrResult {
        // TessBaseAPI cannot read hardware bitmaps — force a software copy.
        val soft = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        val candidates = mutableListOf<OcrResult>()
        if (languages.contains("eng")) candidates.add(runOnce(soft, "eng"))
        if (languages.contains("ara")) candidates.add(runOnce(soft, "ara"))
        if (soft !== bitmap) soft.recycle()
        if (candidates.isEmpty()) return OcrResult("")
        return candidates.maxByOrNull { it.confidence } ?: OcrResult("")
    }

    private fun runOnce(bitmap: Bitmap, lang: String): OcrResult {
        return try {
            val api = apiFor(lang) ?: return OcrResult("", -1f)
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            api.setImage(bitmap)
            val text = api.utF8Text ?: ""
            val confidence = api.meanConfidence().toFloat()
            // 4.9.0 has no Word class: getWords() returns a Pixa. Word text +
            // boxes come from the ResultIterator (RIL_WORD level).
            val words = try {
                val it = api.resultIterator
                if (it == null) {
                    emptyList()
                } else {
                    try {
                        val out = mutableListOf<OcrWord>()
                        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
                        it.begin()
                        do {
                            val wText = it.getUTF8Text(level) ?: continue
                            val rect = it.getBoundingRect(level)
                            val conf = it.confidence(level)
                            out.add(OcrWord(wText, rect.left, rect.top, rect.right, rect.bottom, conf))
                        } while (it.next(level))
                        out
                    } finally {
                        it.delete()
                    }
                }
            } catch (e: Exception) {
                emptyList()
            }
            api.clear()
            OcrResult(text.trim(), confidence, words)
        } catch (e: Exception) {
            OcrResult("", -1f)
        }
    }

    /**
     * Auto-rotate (v1 batch 3): detects the page's orientation in
     * degrees (0/90/180/270). Primary: Tesseract OSD (one fast pass,
     * needs osd.traineddata, bundled in assets). Fallback when OSD is
     * unavailable: OCR the downscaled page at 0/90/180/270 and take the
     * orientation with the highest mean confidence.
     */
    fun detectOrientationDegrees(bitmap: Bitmap): Int {
        val soft = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        try {
            // OSD pass (its own instance — PSM_OSD_ONLY stays there).
            try {
                val osdApi = apiFor("osd")
                osdApi?.setPageSegMode(TessBaseAPI.PageSegMode.PSM_OSD_ONLY)
                osdApi?.setImage(soft)
                val osdText = osdApi?.utF8Text ?: ""
                osdApi?.clear()
                val match = Regex("Orientation in degrees:\\s*(\\d+)").find(osdText)
                val degrees = match?.groupValues?.get(1)?.toIntOrNull()
                if (degrees != null && degrees in setOf(0, 90, 180, 270)) return degrees
            } catch (e: Exception) {
                // OSD unavailable — fall through to the OCR fallback.
            }
            // Fallback: 4-way OCR confidence on a downscaled copy.
            val scale = 800f / maxOf(soft.width, soft.height).toFloat()
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    soft,
                    (soft.width * scale).toInt().coerceAtLeast(1),
                    (soft.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else soft
            var bestDegrees = 0
            var bestConfidence = -1
            for (degrees in listOf(0, 90, 180, 270)) {
                val rotated = if (degrees == 0) small else rotateBitmap(small, degrees)
                try {
                    val engApi = apiFor("eng")
                    engApi?.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                    engApi?.setImage(rotated)
                    engApi?.utF8Text
                    val conf = engApi?.meanConfidence() ?: -1
                    if (conf > bestConfidence) {
                        bestConfidence = conf
                        bestDegrees = degrees
                    }
                    engApi?.clear()
                } catch (e: Exception) {
                    // This rotation failed — keep the best so far.
                } finally {
                    if (rotated !== small) rotated.recycle()
                }
            }
            if (small !== soft) small.recycle()
            return bestDegrees
        } finally {
            if (soft !== bitmap) soft.recycle()
        }
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        val matrix = android.graphics.Matrix()
        matrix.postRotate(degrees.toFloat())
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    override fun close() {
        synchronized(apis) {
            apis.values.forEach { api ->
                try { api.recycle() } catch (e: Exception) { /* already released */ }
            }
            apis.clear()
        }
    }
}
