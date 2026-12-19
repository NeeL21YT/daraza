package com.daraza.app.ai.query

import java.math.BigDecimal

/**
 * Gemini may reword an answer, but it may not introduce numbers. Every rupee amount in its wording must be one of the amounts
 * Daraza computed; if any is not, the wording is discarded and Daraza's own sentence is shown instead.
 */
object AmountGuard {
    private val currency = Regex("(?:₹|Rs\\.?|INR)\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE)
    private val suffixed = Regex("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(?:rupees|rupee|rs\\b|lakh|crore|thousand)", RegexOption.IGNORE_CASE)

    fun amountsIn(text: String): List<Long?> =
        (currency.findAll(text).map { it.groupValues[1] } + suffixed.findAll(text).map { it.groupValues[1] })
            .map { raw -> runCatching { BigDecimal(raw.replace(",", "")).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact() }.getOrNull() }.toList()

    /** True when every amount mentioned is an allowed one (whole-rupee or exact paise form), or when none is mentioned. */
    fun isFaithful(text: String, allowedPaise: Set<Long>): Boolean {
        // "lakh"/"crore"/"thousand" rewrite a number into a different unit: we cannot verify those, so we refuse them.
        if (Regex("\\b(lakh|lakhs|crore|crores|thousand)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return false
        return amountsIn(text).all { it != null && it in allowedPaise }
    }
}
