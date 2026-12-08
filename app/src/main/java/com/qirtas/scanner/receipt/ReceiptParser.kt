package com.qirtas.scanner.receipt

/**
 * Smart receipt mode (v1): extract amount, date and store name from
 * receipt OCR text into an expense record. Pure Kotlin, no ML — the
 * parser is honest about what it found: every field reports whether
 * it was detected, and the UI shows the parsed values for confirmation
 * before saving (never silently invent a total).
 *
 * Amount: a line mentioning a total keyword (total / الإجمالي /
 * المجموع / amount due / المبلغ) wins; otherwise the largest
 * money-like number in the text. Date: dd/mm/yyyy, dd-mm-yyyy or
 * yyyy-mm-dd. Store: the first letter-bearing line, cleaned.
 */
object ReceiptParser {

    data class ReceiptData(
        val storeName: String?,
        val amount: Double?,
        val currency: String?,
        val date: String?,
        val foundAmount: Boolean,
        val foundDate: Boolean,
        val foundStore: Boolean
    )

    private val TOTAL_KEYWORDS = listOf(
        "total", "amount due", "amount", "balance due", "grand total",
        "الإجمالي", "الاجمالي", "المجموع", "المبلغ", "الإجمالي المستحق"
    )

    private val NUMBER = Regex("""\d{1,3}(?:[,\s]\d{3})*(?:[.,]\d{1,2})|\d+[.,]\d{1,2}|\d+""")
    private val DATE_DMY = Regex("""(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{2,4})""")
    private val DATE_YMD = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val CURRENCIES = listOf(
        "EGP" to "EGP", "جنيه" to "EGP", "ج.م" to "EGP", "L.E" to "EGP",
        "$" to "USD", "USD" to "USD", "€" to "EUR", "EUR" to "EUR",
        "£" to "GBP", "ر.س" to "SAR", "SAR" to "SAR"
    )

    fun parse(ocrText: String): ReceiptData {
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val amount = findAmount(lines)
        val date = findDate(lines)
        val store = findStore(lines)
        val currency = findCurrency(ocrText)
        return ReceiptData(
            storeName = store,
            amount = amount,
            currency = currency,
            date = date,
            foundAmount = amount != null,
            foundDate = date != null,
            foundStore = store != null
        )
    }

    private fun findAmount(lines: List<String>): Double? {
        // 1. A line with a total keyword: take its LAST number (the total,
        //    not a quantity or unit price earlier on the line).
        for (line in lines) {
            val lower = line.lowercase()
            if (TOTAL_KEYWORDS.any { lower.contains(it) }) {
                val numbers = NUMBER.findAll(line).map { it.value }.toList()
                parseNumber(numbers.lastOrNull())?.let { return it }
            }
        }
        // 2. Otherwise the largest money-like number (with decimals wins).
        var best: Double? = null
        for (line in lines) {
            for (m in NUMBER.findAll(line)) {
                val v = parseNumber(m.value) ?: continue
                if (v <= 0) continue
                if (best == null || v > best) best = v
            }
        }
        return best
    }

    /** "1,250.50" / "1250,50" / "1250" → 1250.5. Returns null when not a number. */
    fun parseNumber(raw: String?): Double? {
        if (raw == null) return null
        val cleaned = raw.replace(" ", "").replace(",", ".")
        // "1.250.50" (thousands dots + decimal) — keep only the last dot.
        val parts = cleaned.split(".")
        val normalized = if (parts.size > 2) {
            parts.dropLast(1).joinToString("") + "." + parts.last()
        } else cleaned
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun findDate(lines: List<String>): String? {
        for (line in lines) {
            DATE_YMD.find(line)?.let { m ->
                val (y, mo, d) = m.destructured
                return "%04d-%02d-%02d".format(y.toInt(), mo.toInt(), d.toInt())
            }
            DATE_DMY.find(line)?.let { m ->
                val (d, mo, y) = m.destructured
                val year = y.toInt().let { if (it < 100) 2000 + it else it }
                return "%04d-%02d-%02d".format(year, mo.toInt(), d.toInt())
            }
        }
        return null
    }

    private fun findStore(lines: List<String>): String? {
        for (raw in lines) {
            val line = raw.trim().trimStart { !it.isLetterOrDigit() }.trimEnd { !it.isLetterOrDigit() }
            if (line.length < 3) continue
            if (line.count { it.isLetter() } < 3) continue
            // Skip lines that are only a date, a total, or a phone number.
            val lower = line.lowercase()
            if (TOTAL_KEYWORDS.any { lower.contains(it) }) continue
            if (DATE_DMY.containsMatchIn(line) || DATE_YMD.containsMatchIn(line)) continue
            if (line.replace(Regex("[^0-9]"), "").length >= 8 && line.count { it.isLetter() } < 5) continue
            return line.take(40).trim()
        }
        return null
    }

    private fun findCurrency(text: String): String? {
        for ((token, code) in CURRENCIES) {
            if (text.contains(token)) return code
        }
        return null
    }
}
