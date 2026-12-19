package com.daraza.app.util

import com.daraza.app.domain.model.Money

/**
 * Formats money for display in Indian Rupees with Indian digit grouping
 * (last three digits, then groups of two: 12,34,567.89).
 *
 * Pure integer/string arithmetic on paise: no Float, Double or locale-dependent
 * formatting, so output is identical on every device.
 */
object CurrencyFormatter {
    const val RUPEE_SYMBOL = "₹"

    fun formatInr(paise: Long): String {
        val negative = paise < 0
        // Divide first, then negate: safe even for Long.MIN_VALUE.
        val rupees = if (negative) -(paise / 100) else paise / 100
        val remainder = if (negative) -(paise % 100) else paise % 100
        val sign = if (negative) "-" else ""
        return "$sign$RUPEE_SYMBOL${groupIndian(rupees.toString())}.${remainder.toString().padStart(2, '0')}"
    }

    /** Groups a string of decimal digits in the Indian system. */
    fun groupIndian(digits: String): String {
        if (digits.length <= 3) return digits
        val lastThree = digits.takeLast(3)
        val head = digits.dropLast(3)
        val groupedHead = head.reversed().chunked(2).joinToString(",").reversed()
        return "$groupedHead,$lastThree"
    }
}

fun Money.formatInr(): String = CurrencyFormatter.formatInr(paise)
