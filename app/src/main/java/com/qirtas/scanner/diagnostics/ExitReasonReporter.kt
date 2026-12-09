package com.qirtas.scanner.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records why the PREVIOUS process ended (API 30+ only), so a silent
 * exit can be told apart from a Java crash without adb/logcat.
 *
 * Called from QirtasApp.onCreate on every launch. If the previous exit
 * was abnormal (crash, native crash, low-memory kill, ANR, signal),
 * the reason is written to filesDir/exit_reason.txt and shown next to
 * crash.txt in the crash dialog on the next launch.
 * Normal exits write nothing — and any stale exit_reason.txt from an
 * older abnormal exit is deleted (see P2-7), so the dialog never shows
 * an old report as if it were the latest exit.
 *
 * The crash.txt handler cannot see native kills or low-memory kills —
 * this is the diagnostic that covers that blind spot.
 */
object ExitReasonReporter {

    fun record(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val text = buildString {
                for (info in reasons) {
                    // Normal exits carry no diagnostic value.
                    if (info.reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
                        info.reason == ApplicationExitInfo.REASON_USER_STOPPED ||
                        info.reason == ApplicationExitInfo.REASON_EXIT_SELF ||
                        info.reason == ApplicationExitInfo.REASON_UNKNOWN
                    ) continue
                    appendLine("Previous process exit:")
                    appendLine("reason=${reasonName(info.reason)} (${info.reason})")
                    appendLine("description=${info.description}")
                    appendLine("status=${info.status}")
                    appendLine("importance=${info.importance}")
                    appendLine("pss=${info.pss} KB rss=${info.rss} KB")
                    appendLine(
                        "time=" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                            .format(Date(info.timestamp))
                    )
                    appendLine()
                }
            }
            val exitFile = File(context.filesDir, DiagnosticFiles.EXIT_REASON)
            if (text.isNotBlank()) exitFile.writeText(text.toString())
            else exitFile.delete()
        } catch (_: Exception) {
            // Diagnostic only — never break startup.
        }
    }

    fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "UNKNOWN"
    }
}
