package com.qirtas.scanner

import android.app.Application
import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.opencv.android.OpenCVLoader

/**
 * Qirtas — offline document scanner.
 * No network, no account, no telemetry. All processing happens on-device.
 */
class QirtasApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LanguageManager.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        // PdfBox-Android needs its resources (fonts) initialised once before
        // any PDDocument use (android_pdf skill); without this, text/font
        // operations fail at runtime.
        PDFBoxResourceLoader.init(applicationContext)
        // OpenCV ships as a Maven AAR (org.opencv:opencv:4.10.0);
        // initDebug loads the bundled native library.
        if (!OpenCVLoader.initDebug()) {
            // Features that need OpenCV report unavailable; the app stays usable.
            android.util.Log.w("QirtasApp", "OpenCV failed to initialise")
        }
    }
}
