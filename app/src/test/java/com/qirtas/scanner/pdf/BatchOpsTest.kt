package com.qirtas.scanner.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchOpsTest {

    @Test
    fun `pattern with nnn pads to three digits`() {
        assertEquals("invoice-2026-001", BatchRename.applyPattern("invoice-2026-{nnn}", 1, 3))
        assertEquals("invoice-2026-002", BatchRename.applyPattern("invoice-2026-{nnn}", 2, 3))
        assertEquals("invoice-2026-012", BatchRename.applyPattern("invoice-2026-{nnn}", 12, 20))
    }

    @Test
    fun `plain n is not padded, nn pads to two`() {
        assertEquals("scan-1", BatchRename.applyPattern("scan-{n}", 1, 3))
        assertEquals("scan-01", BatchRename.applyPattern("scan-{nn}", 1, 3))
        assertEquals("scan-0001", BatchRename.applyPattern("scan-{nnnn}", 1, 3))
    }

    @Test
    fun `no placeholder appends a number padded to the total width`() {
        assertEquals("report-01", BatchRename.applyPattern("report", 1, 12))
        assertEquals("report-12", BatchRename.applyPattern("report", 12, 12))
        assertEquals("report-1", BatchRename.applyPattern("report", 1, 3))
    }

    @Test
    fun `preview returns the first names only`() {
        assertEquals(
            listOf("invoice-2026-001", "invoice-2026-002"),
            BatchRename.preview("invoice-2026-{nnn}", 5, 2)
        )
    }

    @Test
    fun `trash expires after exactly 30 days`() {
        val now = 1_700_000_000_000L
        val justTrashed = now - 1000L
        val twentyNineDays = now - 29L * 24 * 60 * 60 * 1000
        val thirtyDays = now - 30L * 24 * 60 * 60 * 1000
        assertFalse(TrashBin.isExpired(justTrashed, now))
        assertFalse(TrashBin.isExpired(twentyNineDays, now))
        assertTrue(TrashBin.isExpired(thirtyDays, now))
        assertEquals(30L, TrashBin.daysLeft(justTrashed, now))
        assertEquals(1L, TrashBin.daysLeft(twentyNineDays, now))
        assertEquals(0L, TrashBin.daysLeft(thirtyDays, now))
    }
}
