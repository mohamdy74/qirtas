package com.qirtas.scanner

import android.content.Context

/**
 * OCR engine switch (v1, restored 2026-12-08 after a mistaken removal):
 * Auto (PaddleOCR first, Tesseract fallback) is the default; the user
 * can force PaddleOCR or Tesseract. Stored in private prefs, local only.
 */
object OcrEnginePref {

    enum class Mode { AUTO, PADDLEOCR, TESSERACT }

    private const val PREFS = "ocr_engine"
    private const val KEY_MODE = "mode"

    fun getMode(context: Context): Mode = try {
        Mode.valueOf(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_MODE, Mode.AUTO.name) ?: Mode.AUTO.name
        )
    } catch (e: IllegalArgumentException) {
        Mode.AUTO
    }

    fun setMode(context: Context, mode: Mode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode.name).apply()
    }
}
