package com.qirtas.scanner.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** JVM unit tests for the pure "split for sharing" plan (study rec 15). */
class SplitPlanTest {

    @Test
    fun `small file is one part`() {
        assertEquals(listOf(0..9), SplitPlan.plan(10, 5L * 1024 * 1024, 25L * 1024 * 1024))
    }

    @Test
    fun `200 pages at 100MB split into 25MB parts`() {
        // ~0.5 MB/page -> 50 pages per 25 MB part -> 4 parts.
        val parts = SplitPlan.plan(200, 100L * 1024 * 1024, 25L * 1024 * 1024)
        assertEquals(4, parts.size)
        assertEquals(0..49, parts[0])
        assertEquals(150..199, parts[3])
    }

    @Test
    fun `parts cover every page exactly once`() {
        val parts = SplitPlan.plan(137, 100L * 1024 * 1024, 25L * 1024 * 1024)
        val covered = parts.flatMap { it.toList() }
        assertEquals((0 until 137).toList(), covered)
    }

    @Test
    fun `tiny max part still terminates`() {
        // 1 page per part when even one page exceeds the cap.
        val parts = SplitPlan.plan(3, 90L * 1024 * 1024, 25L * 1024 * 1024)
        assertEquals(listOf(0..0, 1..1, 2..2), parts)
    }

    @Test
    fun `empty pdf rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SplitPlan.plan(0, 0, 25L * 1024 * 1024)
        }
    }

    @Test
    fun `non-positive cap rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SplitPlan.plan(10, 1024, 0)
        }
    }
}
