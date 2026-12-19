package com.daraza.app.util

import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.model.Money

/**
 * Helpers for typing rupee amounts. Pure string handling plus the domain's exact `Money.parseRupees`:
 * an amount is never passed through Float/Double, and more than two decimals is rejected, never rounded.
 */
object AmountInput {
    /** ₹10 trillion has 14 integer digits; nothing bigger is accepted. */
    const val MAX_INTEGER_DIGITS = 14

    /** Keeps digits and at most one '.', at most two decimals, no pointless leading zeros. Safe to call on every keystroke. */
    fun sanitize(raw: String): String {
        val cleaned = raw.replace(',', '.').filter { it.isDigit() || it == '.' }
        val dot = cleaned.indexOf('.')
        val integerPart = (if (dot >= 0) cleaned.substring(0, dot) else cleaned).trimStart('0').take(MAX_INTEGER_DIGITS)
        val decimals = if (dot >= 0) cleaned.substring(dot + 1).filter { it.isDigit() }.take(2) else null
        val intText = if (integerPart.isEmpty() && (dot >= 0 || cleaned.startsWith("0"))) "0" else integerPart
        return if (decimals != null) "$intText.$decimals" else intText
    }

    /** For percentages and day counts: digits and at most one '.', limited decimals/integer digits. */
    fun sanitizeDecimal(raw: String, maxDecimals: Int = 6, maxIntegerDigits: Int = 4): String {
        val cleaned = raw.replace(',', '.').filter { it.isDigit() || it == '.' }
        val dot = cleaned.indexOf('.')
        val integerPart = (if (dot >= 0) cleaned.substring(0, dot) else cleaned).take(maxIntegerDigits)
        if (dot < 0) return integerPart
        val decimals = cleaned.substring(dot + 1).filter { it.isDigit() }.take(maxDecimals)
        return "${integerPart.ifEmpty { "0" }}.$decimals"
    }

    /** Null for blank or unparseable text. */
    fun parse(text: String): Money? {
        val t = text.trim().trimEnd('.')
        if (t.isEmpty()) return null
        return Money.parseRupees(t).getOrNull()
    }

    /** Exact plain text for a field (e.g. 1,040,000 paise -> "10400.00"), used to pre-fill an amount without rounding. */
    fun toFieldText(money: Money): String = money.toRupees().toPlainString()
}
