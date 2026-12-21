package com.daraza.app.feature.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.R
import com.daraza.app.ai.action.AddBorrowerAction
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.intent.Entities
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.ui.components.AmountField
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.util.AmountInput
import java.math.BigDecimal
import java.time.LocalDate

private val EDITABLE_COMPOUND_FREQUENCIES = listOf(
    CompoundingFrequency.MONTHLY,
    CompoundingFrequency.QUARTERLY,
    CompoundingFrequency.HALF_YEARLY,
    CompoundingFrequency.YEARLY,
    CompoundingFrequency.WEEKLY,
    CompoundingFrequency.DAILY,
)

/**
 * Edits all fields of a proposal. Nothing is saved here: applying the edit re-runs the SAME validation as the original
 * request and produces a fresh proposal to confirm. Anything invalid is explained in the chat and the original stays pending.
 */
@Composable
fun EditProposalDialog(action: ProposedAction, onApply: ((Entities) -> Entities) -> Unit, onDismiss: () -> Unit) {
    val today by LocalAppContainer.current.todayTicker.today.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf((action as? AddBorrowerAction)?.name.orEmpty()) }
    var phone by remember { mutableStateOf((action as? AddBorrowerAction)?.phoneNumber.orEmpty()) }
    var borrowerName by remember { mutableStateOf((action as? CreateLoanAction)?.borrowerName.orEmpty()) }
    var amount by remember {
        mutableStateOf(
            rupees(
                when (action) {
                    is CreateLoanAction -> action.principalPaise
                    is EditLoanAction -> action.newPrincipalPaise ?: action.currentPrincipalPaise
                    is RecordRepaymentAction -> action.amountPaise
                    else -> 0
                },
            ),
        )
    }
    var rate by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.rate
                is EditLoanAction -> action.newRate ?: action.currentRate
                else -> ""
            },
        )
    }
    var ratePeriod by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.ratePeriod
                is EditLoanAction -> action.newRatePeriod ?: action.currentRatePeriod
                else -> InterestRatePeriod.MONTHLY
            },
        )
    }
    var customDays by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.customPeriodDays?.toString().orEmpty()
                is EditLoanAction -> (action.newCustomPeriodDays ?: action.currentCustomPeriodDays)?.toString().orEmpty()
                else -> ""
            },
        )
    }
    var calculationType by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.calculationType
                else -> InterestCalculationType.SIMPLE
            },
        )
    }
    var compounding by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.compounding.takeIf { it != CompoundingFrequency.NONE } ?: CompoundingFrequency.MONTHLY
                else -> CompoundingFrequency.MONTHLY
            },
        )
    }
    var loanType by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.loanType
                is EditLoanAction -> when {
                    action.clearMaturityDate -> LoanType.OPEN_ENDED
                    action.newMaturityDate != null -> LoanType.FIXED_TERM
                    else -> action.currentLoanType
                }
                else -> LoanType.OPEN_ENDED
            },
        )
    }
    var date by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> LocalDate.parse(action.lendingDate)
                is RecordRepaymentAction -> LocalDate.parse(action.date)
                else -> null
            },
        )
    }
    var maturityDate by remember {
        mutableStateOf(
            when (action) {
                is CreateLoanAction -> action.maturityDate?.let(LocalDate::parse)
                is EditLoanAction -> when {
                    action.clearMaturityDate -> null
                    action.newMaturityDate != null -> LocalDate.parse(action.newMaturityDate)
                    else -> action.currentMaturityDate?.let(LocalDate::parse)
                }
                else -> null
            },
        )
    }
    var effectiveDate by remember {
        mutableStateOf((action as? EditLoanAction)?.rateEffectiveDate?.let(LocalDate::parse))
    }
    var principalBasis by remember {
        mutableStateOf((action as? RecordRepaymentAction)?.principalBasis ?: InterestPrincipalBasis.REMAINING_PRINCIPAL)
    }

    val parsedAmount = AmountInput.parse(amount)
    val parsedRate = rate.toBigDecimalOrNull()
    val parsedCustomDays = customDays.toIntOrNull()
    val customDaysValid = ratePeriod != InterestRatePeriod.CUSTOM || parsedCustomDays in 1..3650
    val editLendingDate = (action as? EditLoanAction)?.let { LocalDate.parse(it.lendingDate) }
    val createDueValid = action !is CreateLoanAction ||
        loanType == LoanType.OPEN_ENDED ||
        (maturityDate != null && date != null && maturityDate!!.isAfter(date))
    val editDueValid = action !is EditLoanAction ||
        !action.termsEditable ||
        loanType == LoanType.OPEN_ENDED ||
        (maturityDate != null && editLendingDate != null && maturityDate!!.isAfter(editLendingDate))
    val createDueError = if (action is CreateLoanAction && loanType == LoanType.FIXED_TERM && !createDueValid) {
        stringResource(R.string.asst_edit_due_after_lend)
    } else {
        null
    }
    val editDueError = if (action is EditLoanAction && action.termsEditable && loanType == LoanType.FIXED_TERM && !editDueValid) {
        stringResource(R.string.asst_edit_due_after_lend)
    } else {
        null
    }
    val editRateChanged = action is EditLoanAction && (
        (parsedRate?.compareTo(action.currentRate.toBigDecimalOrNull() ?: BigDecimal.ZERO) ?: 0) != 0 ||
            ratePeriod != action.currentRatePeriod ||
            (ratePeriod == InterestRatePeriod.CUSTOM && parsedCustomDays != action.currentCustomPeriodDays)
        )

    val valid = when (action) {
        is AddBorrowerAction -> name.isNotBlank()
        is CreateLoanAction -> borrowerName.isNotBlank() &&
            parsedAmount != null && parsedAmount.isPositive &&
            parsedRate != null && parsedRate.signum() >= 0 &&
            customDaysValid &&
            date != null &&
            createDueValid
        is EditLoanAction -> (!action.termsEditable || (parsedAmount != null && parsedAmount.isPositive && editDueValid)) &&
            parsedRate != null && parsedRate.signum() >= 0 &&
            customDaysValid
        is RecordRepaymentAction -> parsedAmount != null && parsedAmount.isPositive && date != null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.asst_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.asst_edit_note), style = MaterialTheme.typography.bodySmall)
                when (action) {
                    is AddBorrowerAction -> {
                        DarazaTextField(name, { name = it }, stringResource(R.string.asst_edit_name))
                        DarazaTextField(phone, { phone = it }, stringResource(R.string.asst_edit_phone), keyboardType = KeyboardType.Phone)
                    }
                    is CreateLoanAction -> {
                        DarazaTextField(borrowerName, { borrowerName = it }, stringResource(R.string.asst_edit_borrower))
                        AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_lent))
                        DarazaTextField(
                            rate,
                            { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) },
                            stringResource(R.string.asst_edit_rate, stringResource(periodLabel(ratePeriod))),
                            keyboardType = KeyboardType.Decimal,
                        )
                        FieldSectionLabel(stringResource(R.string.asst_edit_rate_period))
                        PillSegmentedTabs(
                            options = InterestRatePeriod.entries,
                            selected = ratePeriod,
                            label = { stringResource(ratePeriodTabLabel(it)) },
                            onSelected = { ratePeriod = it },
                            scrollable = true,
                        )
                        if (ratePeriod == InterestRatePeriod.CUSTOM) {
                            DarazaTextField(
                                customDays,
                                { customDays = it.filter(Char::isDigit).take(4) },
                                stringResource(R.string.field_custom_days),
                                error = if (customDaysValid) null else stringResource(R.string.error_custom_days),
                                supportingText = stringResource(R.string.custom_days_help),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                        FieldSectionLabel(stringResource(R.string.label_interest_type))
                        PillSegmentedTabs(
                            options = InterestCalculationType.entries,
                            selected = calculationType,
                            label = {
                                stringResource(
                                    if (it == InterestCalculationType.SIMPLE) R.string.asst_edit_simple else R.string.asst_edit_compound,
                                )
                            },
                            onSelected = { calculationType = it },
                        )
                        if (calculationType == InterestCalculationType.COMPOUND) {
                            FieldSectionLabel(stringResource(R.string.label_compounding))
                            PillSegmentedTabs(
                                options = EDITABLE_COMPOUND_FREQUENCIES,
                                selected = compounding,
                                label = { stringResource(compoundingLabel(it)) },
                                onSelected = { compounding = it },
                                scrollable = true,
                            )
                        }
                        FieldSectionLabel(stringResource(R.string.label_loan_type))
                        PillSegmentedTabs(
                            options = listOf(LoanType.OPEN_ENDED, LoanType.FIXED_TERM),
                            selected = loanType,
                            label = {
                                stringResource(
                                    if (it == LoanType.OPEN_ENDED) R.string.filter_open_ended else R.string.filter_fixed_term,
                                )
                            },
                            onSelected = { selectedType ->
                                loanType = selectedType
                                if (selectedType == LoanType.OPEN_ENDED) {
                                    maturityDate = null
                                } else if (maturityDate == null) {
                                    val base = date ?: today
                                    maturityDate = maxOf(base.plusMonths(3), today.plusMonths(1))
                                }
                            },
                        )
                        DateField(date, { date = it }, stringResource(R.string.asst_edit_lending_date), maxDate = today)
                        if (loanType == LoanType.FIXED_TERM) {
                            DateField(
                                maturityDate,
                                { maturityDate = it },
                                stringResource(R.string.label_maturity_date),
                                error = createDueError,
                                minDate = (date ?: today).plusDays(1),
                            )
                        }
                    }
                    is EditLoanAction -> {
                        if (action.termsEditable) {
                            AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_lent))
                            FieldSectionLabel(stringResource(R.string.label_loan_type))
                            PillSegmentedTabs(
                                options = listOf(LoanType.OPEN_ENDED, LoanType.FIXED_TERM),
                                selected = loanType,
                                label = {
                                    stringResource(
                                        if (it == LoanType.OPEN_ENDED) R.string.filter_open_ended else R.string.filter_fixed_term,
                                    )
                                },
                                onSelected = { selectedType ->
                                    loanType = selectedType
                                    if (selectedType == LoanType.OPEN_ENDED) {
                                        maturityDate = null
                                    } else if (maturityDate == null) {
                                        val lend = editLendingDate!!
                                        maturityDate = action.currentMaturityDate?.let(LocalDate::parse)?.takeIf { it.isAfter(lend) }
                                            ?: maxOf(lend.plusMonths(3), today.plusMonths(1))
                                    }
                                },
                            )
                            if (loanType == LoanType.FIXED_TERM) {
                                DateField(
                                    maturityDate,
                                    { maturityDate = it },
                                    stringResource(R.string.label_maturity_date),
                                    error = editDueError,
                                    minDate = editLendingDate!!.plusDays(1),
                                )
                            }
                        } else {
                            Text(
                                stringResource(R.string.asst_edit_terms_locked),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DarazaTextField(
                            rate,
                            { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) },
                            stringResource(R.string.asst_edit_rate, stringResource(periodLabel(ratePeriod))),
                            keyboardType = KeyboardType.Decimal,
                        )
                        FieldSectionLabel(stringResource(R.string.asst_edit_rate_period))
                        PillSegmentedTabs(
                            options = InterestRatePeriod.entries,
                            selected = ratePeriod,
                            label = { stringResource(ratePeriodTabLabel(it)) },
                            onSelected = { ratePeriod = it },
                            scrollable = true,
                        )
                        if (ratePeriod == InterestRatePeriod.CUSTOM) {
                            DarazaTextField(
                                customDays,
                                { customDays = it.filter(Char::isDigit).take(4) },
                                stringResource(R.string.field_custom_days),
                                error = if (customDaysValid) null else stringResource(R.string.error_custom_days),
                                supportingText = stringResource(R.string.custom_days_help),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                        if (editRateChanged || effectiveDate != null || action.rateEffectiveDate != null) {
                            DateField(
                                effectiveDate,
                                { effectiveDate = it },
                                stringResource(R.string.asst_edit_effective_date),
                                minDate = editLendingDate!!.plusDays(1),
                            )
                        }
                    }
                    is RecordRepaymentAction -> {
                        AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_paid))
                        DateField(date, { date = it }, stringResource(R.string.asst_edit_payment_date), maxDate = today)
                        if (action.principalBasis != null) {
                            FieldSectionLabel(stringResource(R.string.asst_edit_after_payment_interest))
                            PillSegmentedTabs(
                                options = listOf(InterestPrincipalBasis.REMAINING_PRINCIPAL, InterestPrincipalBasis.FULL_PRINCIPAL),
                                selected = principalBasis,
                                label = {
                                    stringResource(
                                        if (it == InterestPrincipalBasis.REMAINING_PRINCIPAL) R.string.asst_edit_basis_remaining else R.string.asst_edit_basis_full,
                                    )
                                },
                                onSelected = { principalBasis = it },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onApply { e ->
                    when (action) {
                        is AddBorrowerAction -> e.copy(borrowerName = name.trim(), phoneNumber = phone.trim().ifEmpty { null })
                        is CreateLoanAction -> e.copy(
                            borrowerName = borrowerName.trim(),
                            principalPaise = parsedAmount!!.paise,
                            rate = parsedRate!!.stripTrailingZeros().toPlainString(),
                            ratePeriod = ratePeriod,
                            customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) parsedCustomDays else null,
                            interestType = calculationType,
                            compounding = if (calculationType == InterestCalculationType.COMPOUND) compounding else null,
                            loanType = loanType,
                            date = date.toString(),
                            maturityDate = if (loanType == LoanType.FIXED_TERM) maturityDate?.toString() else null,
                        )
                        is EditLoanAction -> e.copy(
                            principalPaise = if (action.termsEditable) parsedAmount!!.paise else e.principalPaise,
                            loanType = if (action.termsEditable) loanType else e.loanType,
                            maturityDate = when {
                                !action.termsEditable -> e.maturityDate
                                loanType == LoanType.FIXED_TERM -> maturityDate?.toString()
                                else -> null
                            },
                            rate = parsedRate!!.stripTrailingZeros().toPlainString(),
                            ratePeriod = ratePeriod,
                            customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) parsedCustomDays else null,
                            date = if (editRateChanged || effectiveDate != null || action.rateEffectiveDate != null) effectiveDate?.toString() else null,
                        )
                        is RecordRepaymentAction -> e.copy(
                            amountPaise = parsedAmount!!.paise,
                            date = date.toString(),
                            interestBasis = if (action.principalBasis != null) principalBasis else e.interestBasis,
                        )
                    }
                }
            }) { Text(stringResource(R.string.asst_edit_review)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun FieldSectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun rupees(paise: Long): String = if (paise <= 0) "" else BigDecimal.valueOf(paise, 2).stripTrailingZeros().toPlainString().let { if (it.contains('E')) BigDecimal.valueOf(paise, 2).toPlainString() else it }

private fun periodLabel(period: InterestRatePeriod): Int = when (period) {
    InterestRatePeriod.DAILY -> R.string.asst_period_day
    InterestRatePeriod.WEEKLY -> R.string.asst_period_week
    InterestRatePeriod.MONTHLY -> R.string.asst_period_month
    InterestRatePeriod.QUARTERLY -> R.string.asst_period_quarter
    InterestRatePeriod.HALF_YEARLY -> R.string.asst_period_half
    InterestRatePeriod.YEARLY -> R.string.asst_period_year
    InterestRatePeriod.CUSTOM -> R.string.asst_period_custom
}

private fun ratePeriodTabLabel(period: InterestRatePeriod): Int = when (period) {
    InterestRatePeriod.DAILY -> R.string.period_day
    InterestRatePeriod.WEEKLY -> R.string.period_week
    InterestRatePeriod.MONTHLY -> R.string.period_month
    InterestRatePeriod.QUARTERLY -> R.string.period_3_months
    InterestRatePeriod.HALF_YEARLY -> R.string.period_6_months
    InterestRatePeriod.YEARLY -> R.string.period_year
    InterestRatePeriod.CUSTOM -> R.string.period_custom
}

private fun compoundingLabel(freq: CompoundingFrequency): Int = when (freq) {
    CompoundingFrequency.NONE -> R.string.compounding_none
    CompoundingFrequency.DAILY -> R.string.compounding_daily
    CompoundingFrequency.WEEKLY -> R.string.compounding_weekly
    CompoundingFrequency.MONTHLY -> R.string.compounding_monthly
    CompoundingFrequency.QUARTERLY -> R.string.compounding_quarterly
    CompoundingFrequency.HALF_YEARLY -> R.string.compounding_half_yearly
    CompoundingFrequency.YEARLY, CompoundingFrequency.ANNIVERSARY -> R.string.compounding_yearly
}
