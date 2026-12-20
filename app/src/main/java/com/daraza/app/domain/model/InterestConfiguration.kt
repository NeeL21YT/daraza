package com.daraza.app.domain.model

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

enum class InterestCalculationType { SIMPLE, COMPOUND }

/**
 * The period a quoted rate refers to: "4% per MONTHLY", "1% per WEEKLY", "3% per CUSTOM (10 days)".
 * This says only how the *quoted rate* is expressed; it is independent of [CompoundingFrequency].
 */
enum class InterestRatePeriod { DAILY, WEEKLY, MONTHLY, QUARTERLY, HALF_YEARLY, YEARLY, CUSTOM }

/**
 * How often accrued interest is capitalised (added to the base that earns interest).
 * Independent of [InterestRatePeriod]: "2% per week, compounded monthly" is valid.
 * [NONE] is required for SIMPLE interest; COMPOUND configurations must use any other value.
 *
 * Periods are counted from the loan's lending date (a loan lent on the 17th compounds on the
 * 17th of each month). [YEARLY] and [ANNIVERSARY] therefore behave identically.
 */
enum class CompoundingFrequency { NONE, DAILY, WEEKLY, MONTHLY, QUARTERLY, HALF_YEARLY, YEARLY, ANNIVERSARY }

enum class DayCountConvention {
    /** Actual days elapsed; the nominal year is 365 days. */
    ACTUAL_365,

    /** Actual days elapsed; the nominal year is 360 days. */
    ACTUAL_360,

    /** Actual days, each calendar year divided by its own length (365 or 366); nominal year for rate conversion is 365. */
    ACTUAL_ACTUAL,

    /** 30E/360: every month has 30 days, the year has 360. Whole months accrue exactly one monthly rate. */
    THIRTY_360,
}

enum class RepaymentAllocation { INTEREST_FIRST, PRINCIPAL_FIRST, PROPORTIONAL }

/** Whether ongoing interest after a partial repayment is calculated on remaining principal or full original loan principal. */
enum class InterestPrincipalBasis { REMAINING_PRINCIPAL, FULL_PRINCIPAL }

/**
 * The immutable interest terms of a loan, taking effect on [effectiveDate].
 *
 * A loan has one configuration from its lending date. A later rate change is a NEW configuration with
 * a later [effectiveDate]; the old one is never edited, so past interest is never rewritten.
 *
 * Design note: one [rate] plus its [ratePeriod] replaces separate annual/monthly/yearly fields. Several
 * nullable rates plus a period allow contradictory states; a single rate makes them unrepresentable.
 *
 * @property rate the rate in **percent** per [ratePeriod] (4 means 4%); never a Double.
 * @property customPeriodDays length of one rate period in days; required if and only if [ratePeriod] is CUSTOM.
 * @property overdueRate percent per the same rate period that REPLACES [rate] for interest accruing after a
 *   fixed-term loan's maturity date. Only allowed (and then required) when [overdueRateEnabled].
 */
data class InterestConfiguration(
    val id: String,
    val calculationType: InterestCalculationType,
    val rate: BigDecimal,
    val ratePeriod: InterestRatePeriod,
    val customPeriodDays: Int? = null,
    val dayCountConvention: DayCountConvention = defaultDayCountFor(ratePeriod),
    val compoundingFrequency: CompoundingFrequency = CompoundingFrequency.NONE,
    val repaymentAllocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
    val overdueRateEnabled: Boolean = false,
    val overdueRate: BigDecimal? = null,
    val effectiveDate: LocalDate,
    val createdAt: Instant,
    val principalBasis: InterestPrincipalBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL,
) {
    companion object {
        /**
         * Default convention by how the rate is quoted. Rates quoted per month (and per quarter, half-year, year,
         * which are whole months) use 30/360, so 2% a month on ₹10,000 is exactly ₹200 per whole month.
         * Rates quoted in days (daily, weekly, custom) use ACTUAL_365, so "1% per week" is 1% per 7 real days.
         */
        fun defaultDayCountFor(period: InterestRatePeriod): DayCountConvention = when (period) {
            InterestRatePeriod.MONTHLY,
            InterestRatePeriod.QUARTERLY,
            InterestRatePeriod.HALF_YEARLY,
            InterestRatePeriod.YEARLY,
            -> DayCountConvention.THIRTY_360

            InterestRatePeriod.DAILY,
            InterestRatePeriod.WEEKLY,
            InterestRatePeriod.CUSTOM,
            -> DayCountConvention.ACTUAL_365
        }
    }
}
