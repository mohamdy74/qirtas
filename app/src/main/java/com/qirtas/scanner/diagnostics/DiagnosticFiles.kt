package com.qirtas.scanner.diagnostics

import android.content.Context
import java.io.File

/** The three diagnostic files: one writer each, one combined consumer. */
object DiagnosticFiles {
    const val CRASH = "crash.txt"
    const val EXIT_REASON = "exit_reason.txt"
    const val CRUMBS = "crumbs.log"

    /** Combined report for the crash dialog, or null when all are absent/blank. */
    fun readCombined(context: Context): String? {
        val parts = listOf(CRASH, EXIT_REASON, CRUMBS).mapNotNull { name ->
            File(context.filesDir, name).takeIf { it.exists() }
                ?.readText()?.takeIf { it.isNotBlank() }
        }
        return parts.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    fun deleteAll(context: Context) {
        listOf(CRASH, EXIT_REASON, CRUMBS).forEach { File(context.filesDir, it).delete() }
    }
}
