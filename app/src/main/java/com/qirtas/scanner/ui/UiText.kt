package com.qirtas.scanner.ui

import android.content.Context
import androidx.core.text.BidiFormatter
import com.qirtas.scanner.R
import com.qirtas.scanner.data.PdfFile

/**
 * P2-b: shared text helpers. Five screens duplicated the bidi wrap and
 * three duplicated the "N pages · size" meta line verbatim.
 */

/** Bidi-safe wrap for file names (Arabic/English mixed names). */
fun bidiWrap(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

/** "N pages · size" line for a PDF file card. */
fun pdfMeta(context: Context, record: PdfFile): String =
    context.resources.getQuantityString(
        R.plurals.pages_count, record.pageCount, record.pageCount
    ) + " · " + android.text.format.Formatter.formatFileSize(context, record.sizeBytes)
