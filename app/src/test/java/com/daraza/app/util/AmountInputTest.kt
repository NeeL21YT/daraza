package com.daraza.app.util

import com.daraza.app.domain.model.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmountInputTest {
    @Test fun `digits pass through`() = assertEquals("25500", AmountInput.sanitize("25500"))
    @Test fun `letters and symbols are dropped`() = assertEquals("1200", AmountInput.sanitize("₹12a0-0"))
    @Test fun `only one decimal point and two decimals`() {
        assertEquals("12.34", AmountInput.sanitize("12.3456"))
        assertEquals("12.34", AmountInput.sanitize("12.34.56"))
        assertEquals("0.5", AmountInput.sanitize(".5"))
    }
    @Test fun `a comma is treated as the decimal separator`() = assertEquals("12.50", AmountInput.sanitize("12,50"))
    @Test fun `leading zeros are removed`() { assertEquals("5", AmountInput.sanitize("0005")); assertEquals("0", AmountInput.sanitize("0")); assertEquals("0.5", AmountInput.sanitize("00.5")) }
    @Test fun `too many integer digits are cut`() = assertEquals(AmountInput.MAX_INTEGER_DIGITS, AmountInput.sanitize("9".repeat(30)).length)
    @Test fun `blank stays blank`() = assertEquals("", AmountInput.sanitize(""))

    @Test fun `parse gives exact paise`() {
        assertEquals(Money(2_550_075), AmountInput.parse("25500.75"))
        assertEquals(Money(1_000_000), AmountInput.parse("10000"))
        assertEquals(Money(150), AmountInput.parse("1.5"))
        assertEquals(Money(100), AmountInput.parse("1."))          // a trailing dot while typing
    }
    @Test fun `parse rejects blank and nonsense`() { assertNull(AmountInput.parse("")); assertNull(AmountInput.parse("  ")); assertNull(AmountInput.parse("abc")) }
    @Test fun `field text round trips exactly`() {
        val m = Money(1_040_000)
        assertEquals("10400.00", AmountInput.toFieldText(m))
        assertEquals(m, AmountInput.parse(AmountInput.toFieldText(m)))
    }
    @Test fun `decimal sanitising for rates`() {
        assertEquals("2", AmountInput.sanitizeDecimal("2"))
        assertEquals("1.5", AmountInput.sanitizeDecimal("1.5"))
        assertEquals("0.123456", AmountInput.sanitizeDecimal("0.1234567"))
        assertEquals("1234", AmountInput.sanitizeDecimal("123456"))
    }
}
