package com.qirtas.scanner.pdf

/**
 * Batch 4 (v1): batch rename + trash bin — pure Kotlin, JVM unit-tested.
 */

/**
 * Batch rename: one pattern renames many files.
 * Placeholders (1-based index):
 *   {n}    → 1, 2, 3 …
 *   {nn}   → 01, 02 … (zero-padded to 2)
 *   {nnn}  → 001, 002 … (zero-padded to 3)
 *   {nnnn} → 0001 … (zero-padded to 4)
 * Example: pattern "invoice-2026-{nnn}" on 3 files →
 *   invoice-2026-001, invoice-2026-002, invoice-2026-003.
 * When the pattern has no placeholder, "-{n}" is appended, zero-padded
 * to the width of the total count (e.g. 12 files → "-01" … "-12").
 */
object BatchRename {
    fun applyPattern(pattern: String, index: Int, total: Int): String {
        require(index in 1..maxOf(1, total)) { "index $index outside 1..$total" }
        var p = pattern.trim()
        if (!p.contains("{n")) {
            val width = maxOf(1, total.toString().length)
            p = "$p-${"{n" + "n".repeat(width - 1) + "}"}"
        }
        // Longest placeholder first — "{nnn}" contains "{nn}".
        return p
            .replace("{nnnn}", index.toString().padStart(4, '0'))
            .replace("{nnn}", index.toString().padStart(3, '0'))
            .replace("{nn}", index.toString().padStart(2, '0'))
            .replace("{n}", index.toString())
    }

    /** Preview of the first [count] names a pattern produces. */
    fun preview(pattern: String, total: Int, count: Int = 3): List<String> =
        (1..minOf(count, total)).map { applyPattern(pattern, it, total) }
}

/** Trash bin (v1 batch 4): deleted files are kept 30 days, then purged. */
object TrashBin {
    const val RETENTION_MS: Long = 30L * 24 * 60 * 60 * 1000

    fun isExpired(deletedAt: Long, now: Long): Boolean =
        now - deletedAt >= RETENTION_MS

    /** Whole days left before a trashed file is purged for good. */
    fun daysLeft(deletedAt: Long, now: Long): Long {
        val left = RETENTION_MS - (now - deletedAt)
        return if (left <= 0) 0 else (left + 24 * 60 * 60 * 1000 - 1) / (24 * 60 * 60 * 1000)
    }
}
