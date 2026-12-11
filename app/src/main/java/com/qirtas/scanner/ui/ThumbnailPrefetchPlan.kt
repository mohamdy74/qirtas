package com.qirtas.scanner.ui

/** Pure, bounded prefetch window for a PDF grid. */
internal object ThumbnailPrefetchPlan {
    fun around(visiblePages: List<Int>, pageCount: Int, radius: Int = 4): List<Int> {
        if (pageCount <= 0 || radius <= 0 || visiblePages.isEmpty()) return emptyList()
        val valid = visiblePages.filter { it in 0 until pageCount }
        if (valid.isEmpty()) return emptyList()
        val first = valid.minOrNull() ?: return emptyList()
        val last = valid.maxOrNull() ?: return emptyList()
        return buildList {
            addAll((maxOf(0, first - radius) until first).toList())
            addAll((last + 1..minOf(pageCount - 1, last + radius)).toList())
        }
    }
}
