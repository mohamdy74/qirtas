package com.qirtas.scanner.receipt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptParserTest {

    @Test
    fun `english receipt total wins over line items`() {
        val text = """
            CARREFOUR
            Milk 2 x 45.00 = 90.00
            Bread 30.00
            TOTAL 120.00 EGP
            08/12/2026
        """.trimIndent()
        val r = ReceiptParser.parse(text)
        assertEquals(120.00, r.amount!!, 0.001)
        assertEquals("CARREFOUR", r.storeName)
        assertEquals("2026-12-08", r.date)
        assertEquals("EGP", r.currency)
        assertTrue(r.foundAmount)
    }

    @Test
    fun `arabic receipt total keyword`() {
        val text = """
            سوبر ماركت النور
            الإجمالي 250.50 جنيه
            08-12-2026
        """.trimIndent()
        val r = ReceiptParser.parse(text)
        assertEquals(250.50, r.amount!!, 0.001)
        assertEquals("2026-12-08", r.date)
        assertEquals("EGP", r.currency)
    }

    @Test
    fun `no total line falls back to largest number`() {
        val text = """
            SHOP
            Item A 15.00
            Item B 99.99
        """.trimIndent()
        val r = ReceiptParser.parse(text)
        assertEquals(99.99, r.amount!!, 0.001)
    }

    @Test
    fun `empty text finds nothing`() {
        val r = ReceiptParser.parse("")
        assertNull(r.amount)
        assertNull(r.date)
        assertNull(r.storeName)
    }

    @Test
    fun `iso date is kept as-is`() {
        val r = ReceiptParser.parse("STORE\nTOTAL 10.00\n2026-12-08")
        assertEquals("2026-12-08", r.date)
    }
}
