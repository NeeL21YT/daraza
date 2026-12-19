package com.daraza.app.util

import com.daraza.app.domain.model.Money
import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyFormatterTest {

    @Test fun zero() = assertEquals("₹0.00", CurrencyFormatter.formatInr(0))

    @Test fun ninetyNineRupees() = assertEquals("₹99.00", CurrencyFormatter.formatInr(9_900))

    @Test fun oneHundredRupees() = assertEquals("₹100.00", CurrencyFormatter.formatInr(10_000))

    @Test fun twelveThousandFiveHundred() = assertEquals("₹12,500.00", CurrencyFormatter.formatInr(1_250_000))

    @Test fun indianGroupingLakhs() = assertEquals("₹12,34,567.89", CurrencyFormatter.formatInr(123_456_789))

    @Test fun thousandsAreGroupedBeforeLakhs() {
        assertEquals("₹999.00", CurrencyFormatter.formatInr(99_900))
        assertEquals("₹1,000.00", CurrencyFormatter.formatInr(100_000))
        assertEquals("₹99,999.00", CurrencyFormatter.formatInr(9_999_900))
        assertEquals("₹1,00,000.00", CurrencyFormatter.formatInr(10_000_000))
    }

    @Test fun croresAndBeyond() {
        assertEquals("₹1,00,00,000.00", CurrencyFormatter.formatInr(1_000_000_000))
        assertEquals("₹1,23,45,67,890.12", CurrencyFormatter.formatInr(12_345_678_9012))
    }

    @Test fun paiseAreAlwaysTwoDigits() {
        assertEquals("₹0.01", CurrencyFormatter.formatInr(1))
        assertEquals("₹0.05", CurrencyFormatter.formatInr(5))
        assertEquals("₹1.10", CurrencyFormatter.formatInr(110))
        assertEquals("₹0.99", CurrencyFormatter.formatInr(99))
    }

    @Test fun negativeAmountsKeepGroupingAndSign() {
        assertEquals("-₹12,34,567.89", CurrencyFormatter.formatInr(-123_456_789))
        assertEquals("-₹0.05", CurrencyFormatter.formatInr(-5))
    }

    @Test fun extremeValuesDoNotOverflow() {
        assertEquals("₹92,23,37,20,36,85,47,758.07", CurrencyFormatter.formatInr(Long.MAX_VALUE))
        assertEquals("-₹92,23,37,20,36,85,47,758.08", CurrencyFormatter.formatInr(Long.MIN_VALUE))
    }

    @Test fun moneyExtensionMatchesFormatter() {
        assertEquals("₹12,34,567.89", Money(123_456_789).formatInr())
        assertEquals("₹0.00", Money.ZERO.formatInr())
    }

    @Test fun groupIndianHandlesShortAndLongDigitStrings() {
        assertEquals("0", CurrencyFormatter.groupIndian("0"))
        assertEquals("999", CurrencyFormatter.groupIndian("999"))
        assertEquals("1,000", CurrencyFormatter.groupIndian("1000"))
        assertEquals("12,345", CurrencyFormatter.groupIndian("12345"))
        assertEquals("1,23,456", CurrencyFormatter.groupIndian("123456"))
        assertEquals("12,34,567", CurrencyFormatter.groupIndian("1234567"))
    }
}
