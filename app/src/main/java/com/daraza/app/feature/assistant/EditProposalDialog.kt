package com.daraza.app.feature.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.ui.components.AmountField
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.util.AmountInput
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Edits the few fields of a proposal. Nothing is saved here: applying the edit re-runs the SAME validation as the original
 * request and produces a fresh proposal to confirm. Anything invalid is explained in the chat and the original stays pending.
 */
@Composable
fun EditProposalDialog(action: ProposedAction, onApply: ((Entities) -> Entities) -> Unit, onDismiss: () -> Unit) {
    val today by LocalAppContainer.current.todayTicker.today.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf((action as? AddBorrowerAction)?.name.orEmpty()) }
    var phone by remember { mutableStateOf((action as? AddBorrowerAction)?.phoneNumber.orEmpty()) }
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
    var date by remember { mutableStateOf<LocalDate?>(when (action) { is CreateLoanAction -> LocalDate.parse(action.lendingDate); is RecordRepaymentAction -> LocalDate.parse(action.date); else -> null }) }

    val parsedAmount = AmountInput.parse(amount)
    val parsedRate = rate.toBigDecimalOrNull()
    val valid = when (action) {
        is AddBorrowerAction -> name.isNotBlank()
        is CreateLoanAction -> parsedAmount != null && parsedAmount.isPositive && parsedRate != null && parsedRate.signum() >= 0 && date != null
        is EditLoanAction -> (!action.termsEditable || (parsedAmount != null && parsedAmount.isPositive)) && parsedRate != null && parsedRate.signum() >= 0
        is RecordRepaymentAction -> parsedAmount != null && parsedAmount.isPositive && date != null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.asst_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.asst_edit_note), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                when (action) {
                    is AddBorrowerAction -> {
                        DarazaTextField(name, { name = it }, stringResource(R.string.asst_edit_name))
                        DarazaTextField(phone, { phone = it }, stringResource(R.string.asst_edit_phone), keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone)
                    }
                    is CreateLoanAction -> {
                        AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_lent))
                        DarazaTextField(rate, { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) }, stringResource(R.string.asst_edit_rate, stringResource(periodLabel(action.ratePeriod))), keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)
                        DateField(date, { date = it }, stringResource(R.string.asst_edit_lending_date), maxDate = today)
                    }
                    is EditLoanAction -> {
                        if (action.termsEditable) {
                            AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_lent))
                        }
                        DarazaTextField(rate, { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) }, stringResource(R.string.asst_edit_rate, stringResource(periodLabel(action.newRatePeriod ?: action.currentRatePeriod))), keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)
                    }
                    is RecordRepaymentAction -> {
                        AmountField(amount, { amount = it }, stringResource(R.string.asst_edit_amount_paid))
                        DateField(date, { date = it }, stringResource(R.string.asst_edit_payment_date), maxDate = today)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onApply { e ->
                    when (action) {
                        is AddBorrowerAction -> e.copy(borrowerName = name.trim(), phoneNumber = phone.trim().ifEmpty { null })
                        is CreateLoanAction -> e.copy(principalPaise = parsedAmount!!.paise, rate = parsedRate!!.stripTrailingZeros().toPlainString(), date = date.toString())
                        is EditLoanAction -> e.copy(
                            principalPaise = if (action.termsEditable) parsedAmount!!.paise else e.principalPaise,
                            rate = parsedRate!!.stripTrailingZeros().toPlainString(),
                        )
                        is RecordRepaymentAction -> e.copy(amountPaise = parsedAmount!!.paise, date = date.toString())
                    }
                }
            }) { Text(stringResource(R.string.asst_edit_review)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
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
