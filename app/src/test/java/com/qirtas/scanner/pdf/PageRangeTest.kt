package com.qirtas.scanner.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** JVM unit tests for the pure-Kotlin page-range parser (Phase 1). */
class PageRangeTest {

    @Test
    fun `single page`() {
        assertEquals(listOf(0), PageRange.parse("1", 5))
    }

    @Test
    fun `range and singles`() {
        assertEquals(listOf(0, 1, 2, 4), PageRange.parse("1-3,5", 5))
    }

    @Test
    fun `spaces and duplicates are normalized`() {
        assertEquals(listOf(0, 1, 2), PageRange.parse(" 1 , 2-3, 2 ", 5))
    }

    @Test
    fun `out of range page is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { PageRange.parse("6", 5) }
    }

    @Test
    fun `reversed range is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { PageRange.parse("3-1", 5) }
    }

    @Test
    fun `non-numeric input is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { PageRange.parse("a-b", 5) }
    }

    @Test
    fun `empty range is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { PageRange.parse("", 5) }
    }

    @Test
    fun `format round-trips`() {
        assertEquals("1-3,5", PageRange.format(listOf(0, 1, 2, 4)))
        assertEquals("2", PageRange.format(listOf(1)))
        assertEquals("", PageRange.format(emptyList()))
    }
}
