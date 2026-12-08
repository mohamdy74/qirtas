package com.qirtas.scanner

import android.content.Context

/**
 * Camera settings (v1). Auto-capture is OPTIONAL and OFF by default —
 * the manual shutter is the default behavior; the user enables
 * auto-capture when they want it (Settings → Camera).
 */
object CameraSettings {

    private const val PREFS = "camera_settings"
    private const val KEY_AUTO_CAPTURE = "auto_capture"

    fun isAutoCapture(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CAPTURE, false)

    fun setAutoCapture(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_CAPTURE, enabled).apply()
    }
}
