package com.daraza.app.domain.model

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainException
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * An exact amount of money: whole paise (1 rupee = 100 paise) in a currency.
 *
 * Rules that every caller can rely on:
 *  - No Float/Double anywhere. Amounts are `Long` paise.
 *  - Arithmetic is overflow-checked: an overflow throws [DomainException] carrying
 *    [DomainError.FinancialOverflow] instead of silently wrapping around.
 *  - Mixing currencies is rejected ([DomainError.CurrencyMismatch]).
 *  - Fractional paise only arise from [timesRate]; that is an explicit rounding boundary
 *    and the rounding mode is a parameter (default [RoundingMode.HALF_UP]).
 *
 * Negative amounts are representable (e.g. interest waivers/adjustments) but callers such as
 * loan and repayment validation reject them where they make no sense.
 */
data class Money(
    val amountInPaise: Long,
    val currencyCode: String = DEFAULT_CURRENCY,
) : Comparable<Money> {

    init {
        require(CURRENCY_PATTERN.matches(currencyCode)) {
            "currencyCode must be a 3-letter upper-case ISO 4217 code, was '$currencyCode'"
        }
    }

    /** Stage 1 name for [amountInPaise]; kept so existing code keeps working. */
    val paise: Long get() = amountInPaise

    val isZero: Boolean get() = amountInPaise == 0L
    val isPositive: Boolean get() = amountInPaise > 0L
    val isNegative: Boolean get() = amountInPaise < 0L

    operator fun plus(other: Money): Money =
        Money(overflowChecked { Math.addExact(amountInPaise, sameCurrency(other).amountInPaise) }, currencyCode)

    operator fun minus(other: Money): Money =
        Money(overflowChecked { Math.subtractExact(amountInPaise, sameCurrency(other).amountInPaise) }, currencyCode)

    operator fun unaryMinus(): Money = Money(overflowChecked { Math.negateExact(amountInPaise) }, currencyCode)

    fun abs(): Money = if (isNegative) -this else this

    operator fun times(multiplier: Long): Money =
        Money(overflowChecked { Math.multiplyExact(amountInPaise, multiplier) }, currencyCode)

    /** `this × rate`, rounded to whole paise with [mode]. [rate] is a fraction (0.04 = 4%). */
    fun timesRate(rate: BigDecimal, mode: RoundingMode = RoundingMode.HALF_UP): Money {
        val product = BigDecimal.valueOf(amountInPaise).multiply(rate).setScale(0, mode)
        return Money(overflowChecked { product.longValueExact() }, currencyCode)
    }

    operator fun times(rate: BigDecimal): Money = timesRate(rate)

    override fun compareTo(other: Money): Int = amountInPaise.compareTo(sameCurrency(other).amountInPaise)

    fun min(other: Money): Money = if (this <= other) this else other
    fun max(other: Money): Money = if (this >= other) this else other

    /** The exact rupee value (scale 2), for display or reporting only. */
    fun toRupees(): BigDecimal = BigDecimal.valueOf(amountInPaise, 2)

    private fun sameCurrency(other: Money): Money {
        if (other.currencyCode != currencyCode) {
            throw DomainException(DomainError.CurrencyMismatch(currencyCode, other.currencyCode))
        }
        return other
    }

    private inline fun <T> overflowChecked(block: () -> T): T = try {
        block()
    } catch (_: ArithmeticException) {
        throw DomainException(DomainError.FinancialOverflow)
    }

    companion object {
        const val DEFAULT_CURRENCY = "INR"
        private val CURRENCY_PATTERN = Regex("[A-Z]{3}")

        val ZERO = Money(0L)

        fun zero(currencyCode: String = DEFAULT_CURRENCY) = Money(0L, currencyCode)
        fun ofPaise(paise: Long, currencyCode: String = DEFAULT_CURRENCY) = Money(paise, currencyCode)

        /** ₹[rupees].[paise]: `ofRupees(25_500, 75)` = ₹25,500.75. [rupees] and [paise] must be non-negative. */
        fun ofRupees(rupees: Long, paise: Int = 0, currencyCode: String = DEFAULT_CURRENCY): Money {
            require(rupees >= 0 && paise in 0..99) { "rupees must be >= 0 and paise 0..99" }
            val total = try {
                Math.addExact(Math.multiplyExact(rupees, 100L), paise.toLong())
            } catch (_: ArithmeticException) {
                throw DomainException(DomainError.FinancialOverflow)
            }
            return Money(total, currencyCode)
        }

        /** Parses a rupee amount such as "25500.75". More than two decimal places is rejected, never rounded. */
        fun parseRupees(text: String, currencyCode: String = DEFAULT_CURRENCY): DomainResult<Money> {
            val value = try {
                BigDecimal(text.trim())
            } catch (_: NumberFormatException) {
                return DomainError.InvalidLoanAmount(0).asFailure()
            }
            if (value.stripTrailingZeros().scale() > 2) return DomainError.InvalidLoanAmount(0).asFailure()
            val paise = try {
                value.movePointRight(2).longValueExact()
            } catch (_: ArithmeticException) {
                return DomainError.FinancialOverflow.asFailure()
            }
            return Money(paise, currencyCode).asSuccess()
        }
    }
}
