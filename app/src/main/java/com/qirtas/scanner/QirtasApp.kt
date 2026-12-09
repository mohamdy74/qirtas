package com.qirtas.scanner

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.opencv.android.OpenCVLoader
import java.io.File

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
        // Crumbs first: every later mark (incl. lifecycle) lands in crumbs.log.
        com.qirtas.scanner.diagnostics.Crumbs.init(this)
        val am = getSystemService(ActivityManager::class.java)
        com.qirtas.scanner.diagnostics.Crumbs.mark(
            "start ${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} " +
            "mem=${am?.memoryClass}/${am?.largeMemoryClass} " +
            "max=${Runtime.getRuntime().maxMemory() / 1048576}MB " +
            "native=${android.os.Debug.getNativeHeapAllocatedSize() / 1048576}MB " +
            "ver=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        )
        // Lifecycle breadcrumbs from the Application (no Activity overrides
        // needed): every create/start/resume/pause/stop/save/destroy is
        // logged with pid, task id and isFinishing. A pid change between
        // two lines proves the process died; finishing=true with the same
        // pid proves the Activity finished while the process lived.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private fun c(a: Activity, ev: String) =
                com.qirtas.scanner.diagnostics.Crumbs.mark(
                    "$ev ${a.javaClass.simpleName} task=${a.taskId} " +
                    "finishing=${a.isFinishing} changingConfig=${a.isChangingConfigurations}"
                )
            override fun onActivityCreated(a: Activity, s: Bundle?) =
                c(a, "created saved=${s != null}")
            override fun onActivityStarted(a: Activity) = c(a, "started")
            override fun onActivityResumed(a: Activity) = c(a, "resumed")
            override fun onActivityPaused(a: Activity) = c(a, "paused")
            override fun onActivityStopped(a: Activity) = c(a, "stopped")
            override fun onActivitySaveInstanceState(a: Activity, o: Bundle) = c(a, "saveState")
            override fun onActivityDestroyed(a: Activity) = c(a, "destroyed")
        })
        registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // OOM fix (2026-12-09): trim used to only log. Now it
                // also releases gradually: the trim level tells each cache how much to drop
                // (never recycle — a bitmap on screen must stay valid,
                // P0-2), which makes them GC-able, and at critical
                // levels we ask the GC to run now instead of after the
                // next allocation fails. The heap snapshot in the crumb
                // is the diagnostic: the next incident records how full
                // the heap actually was.
                com.qirtas.scanner.diagnostics.Crumbs.mark(
                    "trimMemory level=$level " +
                        "${com.qirtas.scanner.diagnostics.MemoryPressure.heapSnapshot()} " +
                        "releasers=${com.qirtas.scanner.diagnostics.MemoryPressure.releaserCount()}"
                )
                com.qirtas.scanner.diagnostics.MemoryPressure.release(level)
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                    System.gc()
                }
            }
            override fun onLowMemory() {
                com.qirtas.scanner.diagnostics.Crumbs.mark(
                    "lowMemory " +
                        com.qirtas.scanner.diagnostics.MemoryPressure.heapSnapshot()
                )
                com.qirtas.scanner.diagnostics.MemoryPressure.release(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                System.gc()
            }
            override fun onConfigurationChanged(c: Configuration) {}
        })
        // Crash reporter (v0.1.0-mvp-4): persist the stack trace of any
        // uncaught crash to crash.txt so a crash on a phone without adb
        // is still diagnosable; the handler rethrows to the default
        // handler afterwards, so crash behaviour is unchanged. The
        // handler receives Throwable, so Error crashes land here too.
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                // Synchronously + fsync: a buffered write could leave an
                // empty file if the process dies right after the crash.
                java.io.FileOutputStream(File(filesDir, com.qirtas.scanner.diagnostics.DiagnosticFiles.CRASH), false).use { out ->
                    out.write(android.util.Log.getStackTraceString(e).toByteArray())
                    out.flush()
                    out.fd.sync()
                }
            } catch (_: Exception) {
            }
            defaultHandler?.uncaughtException(thread, e)
        }
        // Exit reason (v0.1.0-mvp-4): if the PREVIOUS process died silently
        // (native crash / low-memory kill), there is no crash.txt — record
        // Android's own exit reason (API 30+) so the next launch can tell
        // the two apart without adb/logcat.
        com.qirtas.scanner.diagnostics.ExitReasonReporter.record(this)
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
