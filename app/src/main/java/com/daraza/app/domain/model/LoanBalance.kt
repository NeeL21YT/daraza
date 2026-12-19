package com.daraza.app.domain.model

import java.math.BigDecimal
import java.time.LocalDate

/** The rate that applies to interest accruing on [LoanBalance.asOfDate], visible so users can see why interest grows as it does. */
data class EffectiveRate(
    val ratePercent: BigDecimal,
    val ratePeriod: InterestRatePeriod,
    val customPeriodDays: Int?,
    /** True when the overdue rate (rather than the standard rate) is in force. */
    val isOverdueRate: Boolean,
)

/**
 * The single answer to "where does this loan stand on [asOfDate]?". Every screen, the assistant,
 * reports and any future web client must use this object (via `LoanBalanceCalculator`).
 *
 * Rounding: interest components are rounded HALF_UP to whole paise at this reporting boundary,
 * each component separately, so the figures shown always add up exactly.
 *
 * @property accruedInterest interest earned since the last capitalisation, still unpaid.
 * @property capitalizedInterest interest already added to the compounding base, still unpaid.
 * @property totalInterest [accruedInterest] + [capitalizedInterest] (interest still owed).
 * @property interestPaid interest settled by repayments up to [asOfDate].
 * @property totalRepayments all (non-reversed) repayments up to [asOfDate].
 * @property totalOutstanding [outstandingPrincipal] + [totalInterest]: what settles the loan today.
 * @property amountOverdue [totalOutstanding] once a fixed-term loan is past maturity, otherwise zero.
 */
data class LoanBalance(
    val loanId: String,
    val asOfDate: LocalDate,
    val principal: Money,
    val outstandingPrincipal: Money,
    val accruedInterest: Money,
    val capitalizedInterest: Money,
    val totalInterest: Money,
    val interestPaid: Money,
    val totalRepayments: Money,
    val totalOutstanding: Money,
    val amountOverdue: Money,
    val maturityDate: LocalDate?,
    val status: LoanStatus,
    val lastAccrualDate: LocalDate,
    val nextCompoundingDate: LocalDate?,
    val effectiveRate: EffectiveRate,
)
