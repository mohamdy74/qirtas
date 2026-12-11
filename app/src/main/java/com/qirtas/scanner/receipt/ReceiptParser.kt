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

    private val DIGIT = "[0-9٠-٩۰-۹]"
    private val NUMBER = Regex(
        """$DIGIT{1,3}(?:[,.٬\s]$DIGIT{3})*(?:[.,٫]$DIGIT{1,2})|$DIGIT+[.,٫]$DIGIT{1,2}|$DIGIT+"""
    )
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

    private fun moneyCandidates(line: String): List<Double> {
        // Dates and long unformatted identifiers must never compete with prices.
        val normalized = normalizeDigits(line)
        val withoutDates = DATE_YMD.replace(DATE_DMY.replace(normalized, " "), " ")
        return NUMBER.findAll(withoutDates).mapNotNull { match ->
            val raw = match.value
            val digitCount = raw.count { it in '0'..'9' }
            val hasGroupingOrDecimal = raw.any { it == ',' || it == '.' || it == '٬' || it == '٫' }
            if (digitCount >= 8 && !hasGroupingOrDecimal) null else parseNumber(raw)
        }.toList()
    }

    private fun findAmount(lines: List<String>): Double? {
        // 1. A line with a total keyword: take its last valid money candidate,
        //    after removing dates and unformatted phone/ID-like numbers.
        for (line in lines) {
            val lower = normalizeDigits(line).lowercase()
            val isSubtotal = lower.contains("subtotal") || lower.contains("sub-total") || lower.contains("sub total")
            if (!isSubtotal && TOTAL_KEYWORDS.any { lower.contains(it) }) {
                moneyCandidates(line).lastOrNull()?.let { return it }
            }
        }
        // 2. Otherwise use the largest valid money-like number, never a date or phone.
        var best: Double? = null
        for (line in lines) {
            for (value in moneyCandidates(line)) {
                if (value <= 0) continue
                if (best == null || value > best) best = value
            }
        }
        return best
    }

    /**
     * Supports Egyptian/Western and Arabic-Indic digits, comma/dot decimal
     * separators, and grouped thousands: 1,250; 1,250.50; 1.250,50;
     * 1250,50; ١٬٢٥٠٫٥٠.
     */
    fun parseNumber(raw: String?): Double? {
        if (raw == null) return null
        val cleaned = normalizeDigits(raw)
            .replace(" ", "")
            .replace("\u00A0", "")
            .replace("٬", "")
            .replace("٫", ".")
        val comma = cleaned.lastIndexOf(',')
        val dot = cleaned.lastIndexOf('.')
        val normalized = when {
            comma >= 0 && dot >= 0 -> {
                val decimal = if (comma > dot) ',' else '.'
                val grouping = if (decimal == ',') '.' else ','
                cleaned.replace(grouping.toString(), "").replace(decimal, '.')
            }
            comma >= 0 -> {
                if (Regex("""^[0-9]{1,3}(?:,[0-9]{3})+$""").matches(cleaned)) {
                    cleaned.replace(",", "")
                } else cleaned.replace(',', '.')
            }
            dot >= 0 -> {
                if (Regex("""^[0-9]{1,3}(?:\.[0-9]{3})+$""").matches(cleaned)) {
                    cleaned.replace(".", "")
                } else {
                    val parts = cleaned.split('.')
                    if (parts.size > 2) parts.dropLast(1).joinToString("") + "." + parts.last()
                    else cleaned
                }
            }
            else -> cleaned
        }
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun normalizeDigits(value: String): String = buildString(value.length) {
        for (char in value) {
            when (char) {
                in '٠'..'٩' -> append(('0'.code + (char.code - '٠'.code)).toChar())
                in '۰'..'۹' -> append(('0'.code + (char.code - '۰'.code)).toChar())
                else -> append(char)
            }
        }
    }

    private fun validDate(year: Int, month: Int, day: Int): String? {
        if (year !in 1..9999 || month !in 1..12) return null
        val leapYear = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val daysInMonth = when (month) {
            2 -> if (leapYear) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        if (day !in 1..daysInMonth) return null
        return "%04d-%02d-%02d".format(java.util.Locale.US, year, month, day)
    }

    private fun findDate(lines: List<String>): String? {
        for (line in lines) {
            val normalizedLine = normalizeDigits(line)
            DATE_YMD.find(normalizedLine)?.let { m ->
                val (y, mo, d) = m.destructured
                validDate(y.toInt(), mo.toInt(), d.toInt())?.let { return it }
            }
            DATE_DMY.find(normalizedLine)?.let { m ->
                val (d, mo, y) = m.destructured
                val year = y.toInt().let { if (it < 100) 2000 + it else it }
                validDate(year, mo.toInt(), d.toInt())?.let { return it }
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
