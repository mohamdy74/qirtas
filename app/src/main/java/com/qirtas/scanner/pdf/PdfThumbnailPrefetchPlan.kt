package com.qirtas.scanner.pdf

/**
 * Small, direction-aware prefetch window for a PDF grid. Visible cells own
 * their own loads; this plan only warms a few adjacent pages and never queues
 * dozens of off-screen renders ahead of what the user is currently viewing.
 */
internal object PdfThumbnailPrefetchPlan {
    fun around(
        firstVisible: Int,
        lastVisible: Int,
        pageCount: Int,
        movingForward: Boolean,
        behind: Int = 2,
        ahead: Int = 6
    ): List<Int> {
        if (pageCount <= 0 || firstVisible < 0 || lastVisible < firstVisible) return emptyList()
        val first = firstVisible.coerceAtMost(pageCount - 1)
        val last = lastVisible.coerceAtMost(pageCount - 1)
        if (first > last) return emptyList()

        val near = if (movingForward) {
            (last + 1..minOf(pageCount - 1, last + ahead)).toList()
        } else {
            (first - 1 downTo maxOf(0, first - ahead)).toList()
        }
        val far = if (movingForward) {
            (first - 1 downTo maxOf(0, first - behind)).toList()
        } else {
            (last + 1..minOf(pageCount - 1, last + behind)).toList()
        }
        return (near + far).distinct()
    }
}
