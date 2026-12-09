package com.qirtas.scanner.diagnostics

import android.content.Context
import android.os.Process
import java.io.File
import java.io.FileOutputStream

/**
 * Append-only diagnostic trail (crumbs.log in filesDir).
 *
 * Every line carries pid + thread: a pid change between two lines
 * proves the process actually died; the same pid with
 * "destroyed ... finishing=true" proves the Activity finished while
 * the process lived. Each mark is written synchronously with
 * fd.sync() so it survives even a process kill right after the mark.
 * Shown/shared with crash.txt + exit_reason.txt on the next launch.
 *
 * Diagnostic only — never throws. The file is capped (~64KB, oldest
 * lines dropped) so it can't grow without bound.
 */
object Crumbs {

    private var file: File? = null

    fun init(context: Context) {
        val f = File(context.filesDir, DiagnosticFiles.CRUMBS)
        file = f
        try {
            if (f.length() > 64_000) f.writeText(f.readText().takeLast(24_000))
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun mark(tag: String) {
        val f = file ?: return
        try {
            FileOutputStream(f, true).use { out ->
                val line = "${System.currentTimeMillis()} pid=${Process.myPid()} " +
                    "${Thread.currentThread().name} $tag\n"
                out.write(line.toByteArray())
                out.flush()
                out.fd.sync()
            }
        } catch (_: Exception) {
        }
    }
}
