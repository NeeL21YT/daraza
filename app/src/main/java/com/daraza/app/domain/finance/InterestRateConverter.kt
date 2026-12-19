package com.daraza.app.domain.finance

import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestRatePeriod
import java.math.BigDecimal
import java.math.MathContext

/**
 * An exact fraction `numerator / denominator`. Nothing is divided until [applyTo], so a rate such as
 * "1% per week" (= 365/7 % a year) is carried without any rounding and money is divided exactly once.
 */
class ExactRate(val numerator: BigDecimal, val denominator: BigDecimal) {
    init {
        require(denominator.signum() > 0) { "denominator must be positive" }
    }

    fun times(multiplier: Long, divisor: Long): ExactRate =
        ExactRate(numerator.multiply(BigDecimal.valueOf(multiplier)), denominator.multiply(BigDecimal.valueOf(divisor)))

    /** `base × this`, with a single division at 34 significant digits (no rounding to paise here). */
    fun applyTo(base: BigDecimal): BigDecimal =
        base.multiply(numerator).divide(denominator, InterestRateConverter.MC)

    /** Decimal value for display/validation only. */
    fun toBigDecimal(): BigDecimal = numerator.divide(denominator, InterestRateConverter.MC)
}

/**
 * Converts quoted rates into the exact annual rate and the per-compounding-period rate.
 *
 * ## The rule (identical for every convention)
 * A *rate period* is a length of time. A quoted rate r% per period accrues r% for every elapsed
 * period of that length. To compare periods, each convention has a nominal year ("basis"):
 *
 * | convention                    | basis |
 * |-------------------------------|-------|
 * | THIRTY_360, ACTUAL_360        | 360   |
 * | ACTUAL_365, ACTUAL_ACTUAL     | 365   |
 *
 * | rate period  | length in the nominal year | periods per year |
 * |--------------|----------------------------|------------------|
 * | DAILY        | 1 day                      | basis            |
 * | WEEKLY       | 7 days                     | basis / 7        |
 * | MONTHLY      | one twelfth of the year    | 12               |
 * | QUARTERLY    | one quarter of the year    | 4                |
 * | HALF_YEARLY  | half of the year           | 2                |
 * | YEARLY       | the year                   | 1                |
 * | CUSTOM       | customPeriodDays days      | basis / days     |
 *
 * annual rate = rate × periods per year. Nothing is ever "annual divided by 12" unless the quoted
 * period really is a month. Day-based periods (daily, weekly, custom) accrue exactly rate × days / period-days
 * under every convention (ACTUAL_ACTUAL differs only by the 365/366 year-length factor).
 */
object InterestRateConverter {
    val MC: MathContext = MathContext.DECIMAL128
    private val ONE = BigDecimal.ONE

    fun yearBasis(convention: DayCountConvention): Int = when (convention) {
        DayCountConvention.THIRTY_360, DayCountConvention.ACTUAL_360 -> 360
        DayCountConvention.ACTUAL_365, DayCountConvention.ACTUAL_ACTUAL -> 365
    }

    /** The exact nominal annual rate (a fraction: 0.48 = 48%) for [ratePercent] per [period]. */
    fun annualRate(
        ratePercent: BigDecimal,
        period: InterestRatePeriod,
        customPeriodDays: Int?,
        convention: DayCountConvention,
    ): ExactRate {
        val fraction = ratePercent.movePointLeft(2) // exact: 4 -> 0.04
        val basis = BigDecimal.valueOf(yearBasis(convention).toLong())
        return when (period) {
            InterestRatePeriod.MONTHLY -> ExactRate(fraction.multiply(BigDecimal.valueOf(12)), ONE)
            InterestRatePeriod.QUARTERLY -> ExactRate(fraction.multiply(BigDecimal.valueOf(4)), ONE)
            InterestRatePeriod.HALF_YEARLY -> ExactRate(fraction.multiply(BigDecimal.valueOf(2)), ONE)
            InterestRatePeriod.YEARLY -> ExactRate(fraction, ONE)
            InterestRatePeriod.DAILY -> ExactRate(fraction.multiply(basis), ONE)
            InterestRatePeriod.WEEKLY -> ExactRate(fraction.multiply(basis), BigDecimal.valueOf(7))
            InterestRatePeriod.CUSTOM -> {
                val days = requireNotNull(customPeriodDays) { "CUSTOM rate period needs customPeriodDays" }
                require(days > 0) { "customPeriodDays must be positive" }
                ExactRate(fraction.multiply(basis), BigDecimal.valueOf(days.toLong()))
            }
        }
    }

    /**
     * The rate earned by one COMPLETED compounding period: the nominal annual rate times the period's
     * share of the nominal year (A = P × (1 + r)ⁿ uses this r).
     *
     * Example: 12% per quarter compounded quarterly -> annual 48% -> r = 48% / 4 = 12%, under any convention.
     */
    fun periodicRate(annual: ExactRate, frequency: CompoundingFrequency, convention: DayCountConvention): ExactRate {
        val basis = yearBasis(convention).toLong()
        return when (frequency) {
            CompoundingFrequency.NONE -> throw IllegalArgumentException("SIMPLE interest has no compounding period")
            CompoundingFrequency.DAILY -> annual.times(1, basis)
            CompoundingFrequency.WEEKLY -> annual.times(7, basis)
            CompoundingFrequency.MONTHLY -> annual.times(1, 12)
            CompoundingFrequency.QUARTERLY -> annual.times(1, 4)
            CompoundingFrequency.HALF_YEARLY -> annual.times(1, 2)
            CompoundingFrequency.YEARLY, CompoundingFrequency.ANNIVERSARY -> annual
        }
    }
}
