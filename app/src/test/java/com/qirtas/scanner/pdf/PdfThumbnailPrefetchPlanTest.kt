package com.qirtas.scanner.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfThumbnailPrefetchPlanTest {
    @Test
    fun forwardScrollPrioritizesPagesAheadAndKeepsWindowSmall() {
        val pages = PdfThumbnailPrefetchPlan.around(
            firstVisible = 100,
            lastVisible = 105,
            pageCount = 500,
            movingForward = true
        )

        assertEquals(listOf(106, 107, 108, 109, 110, 111, 99, 98), pages)
        assertTrue(pages.size <= 8)
    }

    @Test
    fun reverseScrollPrioritizesPagesBeforeViewport() {
        val pages = PdfThumbnailPrefetchPlan.around(
            firstVisible = 100,
            lastVisible = 105,
            pageCount = 500,
            movingForward = false
        )

        assertEquals(listOf(99, 98, 97, 96, 95, 94, 106, 107), pages)
    }

    @Test
    fun prefetchIsClampedAtBothDocumentBoundaries() {
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6),
            PdfThumbnailPrefetchPlan.around(0, 0, 500, movingForward = true)
        )
        assertEquals(
            listOf(498, 497, 496, 495, 494, 493),
            PdfThumbnailPrefetchPlan.around(499, 499, 500, movingForward = false)
        )
    }

    @Test
    fun invalidRangesReturnNoWork() {
        assertTrue(PdfThumbnailPrefetchPlan.around(-1, 2, 500, true).isEmpty())
        assertTrue(PdfThumbnailPrefetchPlan.around(3, 2, 500, true).isEmpty())
        assertTrue(PdfThumbnailPrefetchPlan.around(0, 1, 0, true).isEmpty())
    }
}
