package com.qirtas.scanner.pdf

import android.app.ActivityManager
import android.content.Context

/**
 * Large-file handling — first-class, not an afterthought (study:
 * large-files-study.md, 2026-12-08; CamScanner's documented failure
 * mode is exactly here: hangs, OOM crashes, cut-off pages and quality
 * loss on big PDFs, even for paid users).
 *
 * Rules enforced by this file, in code — not just in docs:
 * - Streaming everywhere: no whole-file-in-memory loading (merge uses
 *   temp-file backing, compress renders → writes → recycles page by
 *   page, export decodes one page bitmap at a time).
 * - Explicit memory limits as named constants (no magic numbers
 *   scattered through the code).
 * - Progress + cancel on every operation that can exceed ~2 seconds.
 * - Graceful degradation on weak phones: warn first, refuse politely
 *   with a clear message instead of an OOM crash.
 * - Never recompress what's already compressed (see PdfTools.compress:
 *   when the compressed result is not smaller, the original bytes are
 *   copied out untouched — a file once GREW 221% in an early test
 *   because of this; CamScanner has the same flaw, compounding on
 *   every compress).
 * - No artificial limits: no 10-pages-per-document cap, no 50-document
 *   cap (CamScanner free limits). The only limits are physical —
 *   device storage and RAM — and the UI says so.
 */
object MemoryLimits {
    /** Max full-resolution bitmaps held in memory at once, anywhere. */
    const val MAX_FULL_RES_BITMAPS_IN_MEMORY = 3

    /** Thumbnail cache size (matches the PdfViewModel LRU cache). */
    const val THUMBNAIL_CACHE_MAX_ENTRIES = 32

    /** DPI thumbnails render at — never full-res for a list item. */
    const val THUMBNAIL_DPI = 96f

    /** Above this file size, the UI warns the user before starting. */
    const val LARGE_FILE_WARN_BYTES = 50L * 1024 * 1024

    /** Above this file size, compress runs via WorkManager so it
     *  survives rotation and the app going to the background. */
    const val LARGE_FILE_WORKER_BYTES = 25L * 1024 * 1024

    /** "Split for sharing" part size (email attachment limit ~25 MB). */
    const val SHARE_SPLIT_MAX_BYTES = 25L * 1024 * 1024

    /** Refuse a big operation when free RAM is below this — better a
     *  polite refusal than an OOM crash. */
    const val MIN_FREE_MEM_REFUSE_BYTES = 150L * 1024 * 1024

    /** Warn (but proceed) when free RAM is below this. */
    const val LOW_FREE_MEM_WARN_BYTES = 512L * 1024 * 1024

    /** OCR saves after every page (chunked OCR): if the app dies on
     *  page 150, pages 1–149 are already in Room. */
    const val OCR_SAVE_EVERY_PAGES = 1
}

/** Thrown when the user cancels a long operation. Caught by the
 *  ViewModels, which report "cancelled" instead of "failed". */
class OperationCancelledException : Exception("operation cancelled by the user")

/**
 * Progress callback for long PDF operations. Called with
 * (pagesDone, pagesTotal); return false to cancel the operation
 * (the operation then throws [OperationCancelledException]).
 */
typealias ProgressListener = (done: Int, total: Int) -> Boolean

/** One long operation in flight, for the progress + cancel dialog. */
data class LongOperation(
    /** String resource for the operation label. */
    val labelRes: Int,
    val done: Int,
    val total: Int,
    /** Which ViewModel owns it — the dialog cancels the right one. */
    val source: Source
) {
    enum class Source { PDF, SCAN }
}

/** Graceful degradation verdict before starting a big operation. */
object MemoryGuard {

    sealed class Verdict {
        /** Go ahead. */
        object Ok : Verdict()

        /** Go ahead, but the user was warned (long wait expected). */
        data class Warn(val fileMb: Long, val pageCount: Int) : Verdict()

        /** Do not start — refuse politely instead of crashing.
         *  [availMb] is -1 when the OS only reported low-memory. */
        data class Refuse(val fileMb: Long, val availMb: Long) : Verdict()
    }

    /**
     * Assesses whether [fileBytes] / [pageCount] can be processed
     * with the device's currently available RAM. Heuristic, deliberately
     * conservative: a rendered page at 150 DPI is ~5–10 MB of bitmap,
     * and the pipelines hold at most [MemoryLimits.MAX_FULL_RES_BITMAPS_IN_MEMORY]
     * of them — but the OS, the app itself and the PDF structures need
     * headroom too.
     */
    fun assess(context: Context, fileBytes: Long, pageCount: Int): Verdict {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val avail = info.availMem
        val bigFile = fileBytes > MemoryLimits.LARGE_FILE_WARN_BYTES
        val manyPages = pageCount > 100
        val fileMb = fileBytes / (1024 * 1024)
        return when {
            // Refuse: almost no headroom + a genuinely big file.
            avail < MemoryLimits.MIN_FREE_MEM_REFUSE_BYTES &&
                (bigFile || fileBytes > 100L * 1024 * 1024) ->
                Verdict.Refuse(fileMb, avail / (1024 * 1024))
            info.lowMemory && bigFile ->
                Verdict.Refuse(fileMb, -1)
            bigFile || manyPages || avail < MemoryLimits.LOW_FREE_MEM_WARN_BYTES ->
                Verdict.Warn(fileMb, pageCount)
            else -> Verdict.Ok
        }
    }
}

/**
 * Pure split plan for "split for sharing": which page ranges go into
 * each numbered part so every part stays under [maxPartBytes].
 * Pure Kotlin (no Android types) — JVM unit-tested (LargeFilePlanTest).
 */
object SplitPlan {

    /** Returns the page ranges (0-based, inclusive) for each part. */
    fun plan(pageCount: Int, fileBytes: Long, maxPartBytes: Long): List<IntRange> {
        require(pageCount > 0) { "empty PDF" }
        require(maxPartBytes > 0) { "maxPartBytes must be > 0" }
        val perPage = maxOf(1L, fileBytes / pageCount)
        val pagesPerPart = maxOf(1, (maxPartBytes / perPage).toInt())
        val parts = mutableListOf<IntRange>()
        var start = 0
        while (start < pageCount) {
            val end = minOf(pageCount - 1, start + pagesPerPart - 1)
            parts.add(start..end)
            start = end + 1
        }
        return parts
    }
}
