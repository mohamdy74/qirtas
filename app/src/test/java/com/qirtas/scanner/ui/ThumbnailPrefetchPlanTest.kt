package com.qirtas.scanner.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailPrefetchPlanTest {
    @Test fun prefetchWindowIsBoundedAroundVisiblePages() {
        assertEquals((96..99).toList() + (103..106).toList(), ThumbnailPrefetchPlan.around(listOf(100, 101, 102), 500))
    }

    @Test fun firstAndLastPagesNeverProduceOutOfRangeIndices() {
        assertEquals((2..5).toList(), ThumbnailPrefetchPlan.around(listOf(0, 1), 500))
        assertEquals((493..496).toList(), ThumbnailPrefetchPlan.around(listOf(497, 498, 499), 500))
        assertTrue(ThumbnailPrefetchPlan.around(listOf(-4, 500), 500).isEmpty())
    }

    @Test fun emptyDocumentsAndZeroRadiusDoNoPrefetch() {
        assertTrue(ThumbnailPrefetchPlan.around(emptyList(), 500).isEmpty())
        assertTrue(ThumbnailPrefetchPlan.around(listOf(2), 0).isEmpty())
        assertTrue(ThumbnailPrefetchPlan.around(listOf(2), 10, radius = 0).isEmpty())
    }
}
