package com.daraza.app.feature.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.daraza.app.R
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.TransactionType
import java.math.BigDecimal

/*
 * Plain-language names for domain enums. Technical terms always come with a short explanation (the *Desc functions)
 * so that someone new to lending software can still choose correctly.
 */

@StringRes fun LoanStatus.labelRes(): Int = when (this) {
    LoanStatus.ACTIVE -> R.string.status_active
    LoanStatus.MATURED -> R.string.status_matured
    LoanStatus.OVERDUE -> R.string.status_overdue
    LoanStatus.SETTLED -> R.string.status_settled
    LoanStatus.DRAFT -> R.string.status_draft
    LoanStatus.CANCELLED -> R.string.status_cancelled
}

@StringRes fun LoanType.labelRes(): Int = when (this) {
    LoanType.FIXED_TERM -> R.string.loan_type_fixed
    LoanType.OPEN_ENDED -> R.string.loan_type_open
}

@StringRes fun LoanType.descRes(): Int = when (this) {
    LoanType.FIXED_TERM -> R.string.loan_type_fixed_desc
    LoanType.OPEN_ENDED -> R.string.loan_type_open_desc
}

@StringRes fun InterestCalculationType.labelRes(): Int = when (this) {
    InterestCalculationType.SIMPLE -> R.string.calc_simple
    InterestCalculationType.COMPOUND -> R.string.calc_compound
}

@StringRes fun InterestCalculationType.descRes(): Int = when (this) {
    InterestCalculationType.SIMPLE -> R.string.calc_simple_desc
    InterestCalculationType.COMPOUND -> R.string.calc_compound_desc
}

@StringRes fun InterestRatePeriod.labelRes(): Int = when (this) {
    InterestRatePeriod.DAILY -> R.string.period_day
    InterestRatePeriod.WEEKLY -> R.string.period_week
    InterestRatePeriod.MONTHLY -> R.string.period_month
    InterestRatePeriod.QUARTERLY -> R.string.period_3_months
    InterestRatePeriod.HALF_YEARLY -> R.string.period_6_months
    InterestRatePeriod.YEARLY -> R.string.period_year
    InterestRatePeriod.CUSTOM -> R.string.period_custom
}

@StringRes fun CompoundingFrequency.labelRes(): Int = when (this) {
    CompoundingFrequency.NONE -> R.string.compounding_none
    CompoundingFrequency.DAILY -> R.string.compounding_daily
    CompoundingFrequency.WEEKLY -> R.string.compounding_weekly
    CompoundingFrequency.MONTHLY -> R.string.compounding_monthly
    CompoundingFrequency.QUARTERLY -> R.string.compounding_quarterly
    CompoundingFrequency.HALF_YEARLY -> R.string.compounding_half_yearly
    CompoundingFrequency.YEARLY, CompoundingFrequency.ANNIVERSARY -> R.string.compounding_yearly
}

@StringRes fun DayCountConvention.labelRes(): Int = when (this) {
    DayCountConvention.THIRTY_360 -> R.string.daycount_30_360
    DayCountConvention.ACTUAL_365 -> R.string.daycount_act_365
    DayCountConvention.ACTUAL_360 -> R.string.daycount_act_360
    DayCountConvention.ACTUAL_ACTUAL -> R.string.daycount_act_act
}

@StringRes fun DayCountConvention.descRes(): Int = when (this) {
    DayCountConvention.THIRTY_360 -> R.string.daycount_30_360_desc
    DayCountConvention.ACTUAL_365 -> R.string.daycount_act_365_desc
    DayCountConvention.ACTUAL_360 -> R.string.daycount_act_360_desc
    DayCountConvention.ACTUAL_ACTUAL -> R.string.daycount_act_act_desc
}

@StringRes fun RepaymentAllocation.labelRes(): Int = when (this) {
    RepaymentAllocation.INTEREST_FIRST -> R.string.alloc_interest_first
    RepaymentAllocation.PRINCIPAL_FIRST -> R.string.alloc_principal_first
    RepaymentAllocation.PROPORTIONAL -> R.string.alloc_proportional
}

@StringRes fun RepaymentAllocation.descRes(): Int = when (this) {
    RepaymentAllocation.INTEREST_FIRST -> R.string.alloc_interest_first_desc
    RepaymentAllocation.PRINCIPAL_FIRST -> R.string.alloc_principal_first_desc
    RepaymentAllocation.PROPORTIONAL -> R.string.alloc_proportional_desc
}

@StringRes fun PaymentMethod.labelRes(): Int = when (this) {
    PaymentMethod.CASH -> R.string.method_cash
    PaymentMethod.UPI -> R.string.method_upi
    PaymentMethod.BANK_TRANSFER -> R.string.method_bank
    PaymentMethod.OTHER -> R.string.method_other
}

@StringRes fun TransactionType.labelRes(): Int = when (this) {
    TransactionType.LOAN_CREATED -> R.string.tx_loan_created
    TransactionType.REPAYMENT_RECEIVED -> R.string.tx_repayment
    TransactionType.INTEREST_ACCRUED -> R.string.tx_interest_accrued
    TransactionType.INTEREST_CAPITALIZED -> R.string.tx_interest_capitalized
    TransactionType.INTEREST_RATE_CHANGED -> R.string.tx_rate_changed
    TransactionType.LOAN_MATURED -> R.string.tx_matured
    TransactionType.LOAN_OVERDUE -> R.string.tx_overdue
    TransactionType.LOAN_SETTLED -> R.string.tx_settled
    TransactionType.ADJUSTMENT -> R.string.tx_adjustment
    TransactionType.REVERSAL -> R.string.tx_reversal
}

/** "4% per month", "12% per 3 months", "3% every 10 days". */
@Composable
fun rateText(rate: BigDecimal, period: InterestRatePeriod, customPeriodDays: Int?): String {
    val r = rate.stripTrailingZeros().toPlainString()
    return when (period) {
        InterestRatePeriod.DAILY -> stringResource(R.string.rate_per_day, r)
        InterestRatePeriod.WEEKLY -> stringResource(R.string.rate_per_week, r)
        InterestRatePeriod.MONTHLY -> stringResource(R.string.rate_per_month, r)
        InterestRatePeriod.QUARTERLY -> stringResource(R.string.rate_per_3_months, r)
        InterestRatePeriod.HALF_YEARLY -> stringResource(R.string.rate_per_6_months, r)
        InterestRatePeriod.YEARLY -> stringResource(R.string.rate_per_year, r)
        InterestRatePeriod.CUSTOM -> (customPeriodDays ?: 0).let { days -> pluralStringResource(R.plurals.rate_every_days, days, r, days) }
    }
}
