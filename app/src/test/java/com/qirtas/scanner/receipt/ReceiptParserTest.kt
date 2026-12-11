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
    fun `grand total wins over subtotal and tax`() {
        val parsed = ReceiptParser.parse("""
            SHOP
            SUBTOTAL 100.00 EGP
            TAX 14.00 EGP
            TOTAL 114.00 EGP
        """.trimIndent())
        assertEquals(114.0, parsed.amount!!, 0.001)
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
    @Test
    fun `grouped thousands without decimals are not parsed as fractions`() {
        assertEquals(1250.0, ReceiptParser.parseNumber("1,250")!!, 0.001)
        assertEquals(1250.5, ReceiptParser.parseNumber("1,250.50")!!, 0.001)
        assertEquals(1250.5, ReceiptParser.parseNumber("1.250,50")!!, 0.001)
        assertEquals(1250.5, ReceiptParser.parseNumber("1250,50")!!, 0.001)
        assertEquals(1250.5, ReceiptParser.parseNumber("1.250.50")!!, 0.001)
        assertEquals(1250500.0, ReceiptParser.parseNumber("1.250.500")!!, 0.001)
    }

    @Test
    fun `arabic indic receipt numbers and dates are normalized`() {
        val parsed = ReceiptParser.parse("""
            سوبر ماركت النور
            الإجمالي ١٬٢٥٠٫٥٠ جنيه
            ٠٨-١٢-٢٠٢٦
        """.trimIndent())
        assertEquals(1250.5, parsed.amount!!, 0.001)
        assertEquals("2026-12-08", parsed.date)
        assertEquals("EGP", parsed.currency)
    }

    @Test
    fun `impossible dates are rejected`() {
        val parsed = ReceiptParser.parse("STORE\nTOTAL 10.00\n31/02/2026")
        assertNull(parsed.date)
    }

    @Test
    fun `fallback amount ignores date components`() {
        val parsed = ReceiptParser.parse("SHOP\nItem 50.00\nDate 08/12/2026")
        assertEquals(50.0, parsed.amount!!, 0.001)
    }

    @Test
    fun `fallback amount ignores unformatted phone and invoice identifiers`() {
        val parsed = ReceiptParser.parse("SHOP\nPhone 01012345678\nInvoice 1234567890\nItem 20.00")
        assertEquals(20.0, parsed.amount!!, 0.001)
    }

}
