package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.daraza.app.R
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.feature.common.descRes
import com.daraza.app.feature.common.labelRes
import com.daraza.app.feature.common.rateText
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import java.time.LocalDate

/**
 * The terms of a loan in plain words. Used on the review step and the loan-details screen so both always say the same thing.
 * [borrowerName]/[principal]/[lendingDate] are shown first; the configuration supplies the interest terms.
 */
@Composable
fun LoanTermsSummary(
    borrowerName: String?,
    principal: Money?,
    lendingDate: LocalDate,
    loanType: LoanType,
    maturityDate: LocalDate?,
    configuration: InterestConfiguration,
) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    Column {
        if (borrowerName != null) {
            ValueRow(stringResource(R.string.label_borrower), borrowerName)
            HorizontalDivider(color = divider)
        }
        if (principal != null) {
            ValueRow(stringResource(R.string.label_amount_lent), CurrencyFormatter.formatInr(principal.amountInPaise))
            HorizontalDivider(color = divider)
        }
        ValueRow(stringResource(R.string.label_lending_date), DateFormatter.format(lendingDate))
        HorizontalDivider(color = divider)
        ValueRow(stringResource(R.string.label_loan_type), stringResource(loanType.labelRes()))
        HorizontalDivider(color = divider)
        ValueRow(
            stringResource(R.string.label_maturity_date),
            if (loanType == LoanType.FIXED_TERM && maturityDate != null) DateFormatter.format(maturityDate) else stringResource(R.string.open_ended_no_maturity),
        )
        HorizontalDivider(color = divider)
        ValueRow(stringResource(R.string.label_interest_rate), rateText(configuration.rate, configuration.ratePeriod, configuration.customPeriodDays))
        HorizontalDivider(color = divider)
        ValueRow(stringResource(R.string.label_interest_type), stringResource(configuration.calculationType.labelRes()))
        if (configuration.calculationType == InterestCalculationType.COMPOUND && configuration.compoundingFrequency != CompoundingFrequency.NONE) {
            HorizontalDivider(color = divider)
            ValueRow(stringResource(R.string.label_compounding), stringResource(configuration.compoundingFrequency.labelRes()))
        }
        HorizontalDivider(color = divider)
        ValueRow(stringResource(R.string.label_day_counting), stringResource(configuration.dayCountConvention.labelRes()))
        HorizontalDivider(color = divider)
        ValueRow(stringResource(R.string.label_repayments_go_to), stringResource(configuration.repaymentAllocation.labelRes()))
        if (configuration.overdueRateEnabled && configuration.overdueRate != null) {
            HorizontalDivider(color = divider)
            ValueRow(
                stringResource(R.string.label_overdue_rate),
                rateText(configuration.overdueRate, configuration.ratePeriod, configuration.customPeriodDays),
            )
        }
    }
}
