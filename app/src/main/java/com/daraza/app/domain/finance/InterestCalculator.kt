package com.daraza.app.domain.finance

import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Interest over ONE uninterrupted segment [start, end): no repayment, rate change, maturity or
 * capitalisation date falls strictly inside it. The engine splits time into such segments.
 *
 * @property ratePercent the rate actually in force (standard or overdue), per the configuration's rate period.
 * @property isFullCompoundingPeriod true when [start, end) is exactly one compounding period (boundary to boundary).
 */
data class SegmentInput(
    val start: LocalDate,
    val end: LocalDate,
    val principal: BigDecimal,
    val capitalized: BigDecimal,
    val configuration: InterestConfiguration,
    val ratePercent: BigDecimal,
    val isFullCompoundingPeriod: Boolean,
)

/**
 * @property accrued interest added to the uncapitalised bucket.
 * @property capitalized interest added directly to the capitalised bucket (a completed compounding period).
 * Both are unrounded: rounding happens only at explicit boundaries (see FINANCIAL_ENGINE.md).
 */
data class SegmentInterest(val accrued: BigDecimal, val capitalized: BigDecimal)

interface InterestCalculator {
    fun accrue(input: SegmentInput): SegmentInterest

    companion object {
        fun forType(type: InterestCalculationType): InterestCalculator = when (type) {
            InterestCalculationType.SIMPLE -> SimpleInterestCalculator
            InterestCalculationType.COMPOUND -> CompoundInterestCalculator
        }
    }
}

/**
 * I = P × R × T on the outstanding principal only. Never capitalises: interest does not earn interest.
 * T comes from the day-count convention; R is the exact annual rate converted from the quoted rate period.
 */
object SimpleInterestCalculator : InterestCalculator {
    override fun accrue(input: SegmentInput): SegmentInterest {
        val cfg = input.configuration
        val annual = InterestRateConverter.annualRate(input.ratePercent, cfg.ratePeriod, cfg.customPeriodDays, cfg.dayCountConvention)
        val interest = DayCountCalculator.accrual(input.principal, annual, input.start, input.end, cfg.dayCountConvention)
        return SegmentInterest(accrued = interest, capitalized = BigDecimal.ZERO)
    }
}

/**
 * Interest on (outstanding principal + capitalised interest).
 *  - A COMPLETE compounding period earns exactly the periodic rate r: base × r, so n completed periods give P(1+r)ⁿ.
 *  - An INCOMPLETE period (a stub before/after a repayment, rate change or the as-of date) earns day-count simple
 *    interest on the base.
 */
object CompoundInterestCalculator : InterestCalculator {
    override fun accrue(input: SegmentInput): SegmentInterest {
        val cfg = input.configuration
        val base = input.principal.add(input.capitalized)
        val annual = InterestRateConverter.annualRate(input.ratePercent, cfg.ratePeriod, cfg.customPeriodDays, cfg.dayCountConvention)
        return if (input.isFullCompoundingPeriod) {
            val periodic = InterestRateConverter.periodicRate(annual, cfg.compoundingFrequency, cfg.dayCountConvention)
            SegmentInterest(accrued = BigDecimal.ZERO, capitalized = periodic.applyTo(base))
        } else {
            SegmentInterest(
                accrued = DayCountCalculator.accrual(base, annual, input.start, input.end, cfg.dayCountConvention),
                capitalized = BigDecimal.ZERO,
            )
        }
    }
}
