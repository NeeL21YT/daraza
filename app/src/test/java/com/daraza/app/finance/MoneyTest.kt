package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainException
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.Money
import java.math.BigDecimal
import java.math.RoundingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MoneyTest {

    @Test fun `rupees convert to exact paise`() {
        assertEquals(100L, Money.ofRupees(1).amountInPaise)
        assertEquals(1_000_000L, Money.ofRupees(10_000).amountInPaise)
        assertEquals(2_550_075L, Money.ofRupees(25_500, 75).amountInPaise)
    }

    @Test fun `default currency is INR`() = assertEquals("INR", Money(5).currencyCode)

    @Test fun `stage 1 paise accessor still works`() = assertEquals(123_456_789L, Money(123_456_789).paise)

    @Test fun `addition and subtraction are exact`() {
        assertEquals(Money(350), Money(100) + Money(250))
        assertEquals(Money(-150), Money(100) - Money(250))
        assertEquals(Money(-100), -Money(100))
        assertEquals(Money(100), Money(-100).abs())
    }

    @Test fun `comparison uses paise`() {
        assertTrue(Money(1) < Money(2))
        assertTrue(Money(2) >= Money(2))
        assertEquals(Money(1), Money(1).min(Money(2)))
        assertEquals(Money(2), Money(1).max(Money(2)))
    }

    @Test fun `multiplication by a rate rounds half up to a paise`() {
        assertEquals(Money(40_000), Money(1_000_000).timesRate(BigDecimal("0.04")))
        assertEquals(Money(1), Money(50).timesRate(BigDecimal("0.01")))     // 0.5 -> 1
        assertEquals(Money(0), Money(49).timesRate(BigDecimal("0.01")))     // 0.49 -> 0
        assertEquals(Money(2), Money(150).timesRate(BigDecimal("0.01")))    // 1.5 -> 2
        assertEquals(Money(1), Money(150).timesRate(BigDecimal("0.01"), RoundingMode.DOWN))
        assertEquals(Money(-1), Money(-50).timesRate(BigDecimal("0.01")))   // HALF_UP rounds away from zero
    }

    @Test fun `multiplication by an integer is exact`() = assertEquals(Money(3_000), Money(1_000) * 3L)

    @Test fun `addition overflow is detected not wrapped`() = assertOverflow { Money(Long.MAX_VALUE) + Money(1) }

    @Test fun `subtraction overflow is detected`() = assertOverflow { Money(Long.MIN_VALUE) - Money(1) }

    @Test fun `multiplication overflow is detected`() = assertOverflow { Money(Long.MAX_VALUE) * 2L }

    @Test fun `negating the minimum value overflows`() = assertOverflow { -Money(Long.MIN_VALUE) }

    @Test fun `rate multiplication overflow is detected`() = assertOverflow { Money(Long.MAX_VALUE).timesRate(BigDecimal(10)) }

    @Test fun `mixing currencies is rejected`() {
        try {
            Money(1, "INR") + Money(1, "USD")
            fail("expected currency mismatch")
        } catch (e: DomainException) {
            assertTrue(e.error is DomainError.CurrencyMismatch)
        }
    }

    @Test fun `currencies make otherwise equal amounts different`() = assertNotEquals(Money(1, "INR"), Money(1, "USD"))

    @Test(expected = IllegalArgumentException::class) fun `invalid currency code is rejected`() { Money(1, "rupee") }

    @Test fun `parseRupees reads exact amounts`() {
        assertEquals(Money(2_550_075), Money.parseRupees("25500.75").getOrThrow())
        assertEquals(Money(1_000_000), Money.parseRupees("10000").getOrThrow())
        assertEquals(Money(10), Money.parseRupees("0.10").getOrThrow())
    }

    @Test fun `parseRupees never rounds extra decimals`() {
        assertTrue(Money.parseRupees("1.005").errorOrNull() != null)
        assertTrue(Money.parseRupees("abc").errorOrNull() != null)
    }

    @Test fun `parseRupees accepts trailing zeros beyond two places`() = assertEquals(Money(100), Money.parseRupees("1.000").getOrThrow())

    @Test fun `parseRupees flags overflow`() {
        val result = Money.parseRupees("99999999999999999999")
        assertTrue(result is DomainResult.Failure && result.error == DomainError.FinancialOverflow)
    }

    @Test fun `toRupees is the exact decimal value`() = assertEquals(BigDecimal("25500.75"), Money(2_550_075).toRupees())

    @Test fun `sign helpers`() {
        assertTrue(Money(0).isZero); assertFalse(Money(0).isPositive)
        assertTrue(Money(1).isPositive); assertTrue(Money(-1).isNegative)
    }

    private fun assertOverflow(block: () -> Unit) {
        try {
            block()
            fail("expected overflow")
        } catch (e: DomainException) {
            assertEquals(DomainError.FinancialOverflow, e.error)
        }
    }
}
