package com.daraza.app.feature.assistant

import androidx.annotation.StringRes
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
import com.daraza.app.ai.AiStrings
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
fun EditProposalDialog(
    action: ProposedAction,
    respondInHindi: Boolean = false,
    onApply: ((Entities) -> Entities) -> Unit,
    onDismiss: () -> Unit,
) {
    val hi = respondInHindi || AiStrings.containsDevanagari(action.card.title)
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
        editText(hi, R.string.asst_edit_due_after_lend, "अंतिम तिथि कर्ज़ देने की तारीख के बाद की होनी चाहिए।")
    } else {
        null
    }
    val editDueError = if (action is EditLoanAction && action.termsEditable && loanType == LoanType.FIXED_TERM && !editDueValid) {
        editText(hi, R.string.asst_edit_due_after_lend, "अंतिम तिथि कर्ज़ देने की तारीख के बाद की होनी चाहिए।")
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
        title = { Text(editText(hi, R.string.asst_edit_title, "विवरण बदलें")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(editText(hi, R.string.asst_edit_note, "इससे केवल यह कार्ड अपडेट होता है। पुष्टि दबाने से पहले कुछ भी सेव नहीं होता।"), style = MaterialTheme.typography.bodySmall)
                when (action) {
                    is AddBorrowerAction -> {
                        DarazaTextField(name, { name = it }, editText(hi, R.string.asst_edit_name, "उधारकर्ता का नाम"))
                        DarazaTextField(phone, { phone = it }, editText(hi, R.string.asst_edit_phone, "फ़ोन नंबर (वैकल्पिक)"), keyboardType = KeyboardType.Phone)
                    }
                    is CreateLoanAction -> {
                        DarazaTextField(borrowerName, { borrowerName = it }, editText(hi, R.string.asst_edit_borrower, "उधारकर्ता"))
                        AmountField(amount, { amount = it }, editText(hi, R.string.asst_edit_amount_lent, "दी गई राशि"))
                        DarazaTextField(
                            rate,
                            { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) },
                            if (hi) "ब्याज दर (% ${periodLabelHindi(ratePeriod)})" else stringResource(R.string.asst_edit_rate, stringResource(periodLabel(ratePeriod))),
                            keyboardType = KeyboardType.Decimal,
                        )
                        FieldSectionLabel(editText(hi, R.string.asst_edit_rate_period, "ब्याज अवधि"))
                        PillSegmentedTabs(
                            options = InterestRatePeriod.entries,
                            selected = ratePeriod,
                            label = { ratePeriodTabText(it, hi) },
                            onSelected = { ratePeriod = it },
                            scrollable = true,
                        )
                        if (ratePeriod == InterestRatePeriod.CUSTOM) {
                            DarazaTextField(
                                customDays,
                                { customDays = it.filter(Char::isDigit).take(4) },
                                editText(hi, R.string.field_custom_days, "कस्टम अवधि (दिन)"),
                                error = if (customDaysValid) null else editText(hi, R.string.error_custom_days, "1 से 3650 के बीच दिन लिखें"),
                                supportingText = editText(hi, R.string.custom_days_help, "हर कितने दिन में यह ब्याज दर लागू होगी"),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                        FieldSectionLabel(editText(hi, R.string.label_interest_type, "ब्याज का प्रकार"))
                        PillSegmentedTabs(
                            options = InterestCalculationType.entries,
                            selected = calculationType,
                            label = {
                                if (it == InterestCalculationType.SIMPLE) editText(hi, R.string.asst_edit_simple, "साधारण")
                                else editText(hi, R.string.asst_edit_compound, "चक्रवृद्धि")
                            },
                            onSelected = { calculationType = it },
                        )
                        if (calculationType == InterestCalculationType.COMPOUND) {
                            FieldSectionLabel(editText(hi, R.string.label_compounding, "चक्रवृद्धि अवधि"))
                            PillSegmentedTabs(
                                options = EDITABLE_COMPOUND_FREQUENCIES,
                                selected = compounding,
                                label = { compoundingText(it, hi) },
                                onSelected = { compounding = it },
                                scrollable = true,
                            )
                        }
                        FieldSectionLabel(editText(hi, R.string.label_loan_type, "कर्ज़ का प्रकार"))
                        PillSegmentedTabs(
                            options = listOf(LoanType.OPEN_ENDED, LoanType.FIXED_TERM),
                            selected = loanType,
                            label = {
                                if (it == LoanType.OPEN_ENDED) editText(hi, R.string.filter_open_ended, "अनिश्चित अवधि")
                                else editText(hi, R.string.filter_fixed_term, "नियत अवधि")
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
                        DateField(date, { date = it }, editText(hi, R.string.asst_edit_lending_date, "कर्ज़ देने की तारीख"), maxDate = today)
                        if (loanType == LoanType.FIXED_TERM) {
                            DateField(
                                maturityDate,
                                { maturityDate = it },
                                editText(hi, R.string.label_maturity_date, "अंतिम (देय) तिथि"),
                                error = createDueError,
                                minDate = (date ?: today).plusDays(1),
                            )
                        }
                    }
                    is EditLoanAction -> {
                        if (action.termsEditable) {
                            AmountField(amount, { amount = it }, editText(hi, R.string.asst_edit_amount_lent, "दी गई राशि"))
                            FieldSectionLabel(editText(hi, R.string.label_loan_type, "कर्ज़ का प्रकार"))
                            PillSegmentedTabs(
                                options = listOf(LoanType.OPEN_ENDED, LoanType.FIXED_TERM),
                                selected = loanType,
                                label = {
                                    if (it == LoanType.OPEN_ENDED) editText(hi, R.string.filter_open_ended, "अनिश्चित अवधि")
                                    else editText(hi, R.string.filter_fixed_term, "नियत अवधि")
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
                                    editText(hi, R.string.label_maturity_date, "अंतिम (देय) तिथि"),
                                    error = editDueError,
                                    minDate = editLendingDate!!.plusDays(1),
                                )
                            }
                        } else {
                            Text(
                                editText(
                                    hi,
                                    R.string.asst_edit_terms_locked,
                                    "इस कर्ज़ पर पहले से भुगतान दर्ज हैं, इसलिए राशि और अंतिम तिथि नहीं बदली जा सकतीं; केवल आगे की ब्याज दर बदल सकते हैं।",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DarazaTextField(
                            rate,
                            { rate = it.filter { c -> c.isDigit() || c == '.' }.take(10) },
                            if (hi) "ब्याज दर (% ${periodLabelHindi(ratePeriod)})" else stringResource(R.string.asst_edit_rate, stringResource(periodLabel(ratePeriod))),
                            keyboardType = KeyboardType.Decimal,
                        )
                        FieldSectionLabel(editText(hi, R.string.asst_edit_rate_period, "ब्याज अवधि"))
                        PillSegmentedTabs(
                            options = InterestRatePeriod.entries,
                            selected = ratePeriod,
                            label = { ratePeriodTabText(it, hi) },
                            onSelected = { ratePeriod = it },
                            scrollable = true,
                        )
                        if (ratePeriod == InterestRatePeriod.CUSTOM) {
                            DarazaTextField(
                                customDays,
                                { customDays = it.filter(Char::isDigit).take(4) },
                                editText(hi, R.string.field_custom_days, "कस्टम अवधि (दिन)"),
                                error = if (customDaysValid) null else editText(hi, R.string.error_custom_days, "1 से 3650 के बीच दिन लिखें"),
                                supportingText = editText(hi, R.string.custom_days_help, "हर कितने दिन में यह ब्याज दर लागू होगी"),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                        if (editRateChanged || effectiveDate != null || action.rateEffectiveDate != null) {
                            DateField(
                                effectiveDate,
                                { effectiveDate = it },
                                editText(hi, R.string.asst_edit_effective_date, "ब्याज दर लागू होने की तारीख (वैकल्पिक)"),
                                minDate = editLendingDate!!.plusDays(1),
                            )
                        }
                    }
                    is RecordRepaymentAction -> {
                        AmountField(amount, { amount = it }, editText(hi, R.string.asst_edit_amount_paid, "प्राप्त राशि"))
                        DateField(date, { date = it }, editText(hi, R.string.asst_edit_payment_date, "भुगतान की तारीख"), maxDate = today)
                        if (action.principalBasis != null) {
                            FieldSectionLabel(editText(hi, R.string.asst_edit_after_payment_interest, "भुगतान के बाद ब्याज"))
                            PillSegmentedTabs(
                                options = listOf(InterestPrincipalBasis.REMAINING_PRINCIPAL, InterestPrincipalBasis.FULL_PRINCIPAL),
                                selected = principalBasis,
                                label = {
                                    if (it == InterestPrincipalBasis.REMAINING_PRINCIPAL) editText(hi, R.string.asst_edit_basis_remaining, "शेष पर")
                                    else editText(hi, R.string.asst_edit_basis_full, "पूरी राशि पर")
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
            }) { Text(editText(hi, R.string.asst_edit_review, "समीक्षा करें")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(editText(hi, R.string.action_cancel, "रद्द करें")) } },
    )
}

@Composable
private fun editText(hi: Boolean, @StringRes resId: Int, hindi: String): String =
    if (hi) hindi else stringResource(resId)

private fun periodLabelHindi(period: InterestRatePeriod): String = when (period) {
    InterestRatePeriod.DAILY -> "प्रति दिन"
    InterestRatePeriod.WEEKLY -> "प्रति सप्ताह"
    InterestRatePeriod.MONTHLY -> "प्रति माह"
    InterestRatePeriod.QUARTERLY -> "प्रति तिमाही"
    InterestRatePeriod.HALF_YEARLY -> "प्रति छमाही"
    InterestRatePeriod.YEARLY -> "प्रति वर्ष"
    InterestRatePeriod.CUSTOM -> "प्रति अवधि"
}

@Composable
private fun ratePeriodTabText(period: InterestRatePeriod, hi: Boolean): String = if (hi) {
    when (period) {
        InterestRatePeriod.DAILY -> "प्रति दिन"
        InterestRatePeriod.WEEKLY -> "प्रति सप्ताह"
        InterestRatePeriod.MONTHLY -> "प्रति माह"
        InterestRatePeriod.QUARTERLY -> "3 माह"
        InterestRatePeriod.HALF_YEARLY -> "6 माह"
        InterestRatePeriod.YEARLY -> "प्रति वर्ष"
        InterestRatePeriod.CUSTOM -> "कस्टम"
    }
} else {
    stringResource(ratePeriodTabLabel(period))
}

@Composable
private fun compoundingText(freq: CompoundingFrequency, hi: Boolean): String = if (hi) {
    when (freq) {
        CompoundingFrequency.NONE -> "नहीं"
        CompoundingFrequency.DAILY -> "दैनिक"
        CompoundingFrequency.WEEKLY -> "साप्ताहिक"
        CompoundingFrequency.MONTHLY -> "मासिक"
        CompoundingFrequency.QUARTERLY -> "तिमाही"
        CompoundingFrequency.HALF_YEARLY -> "छमाही"
        CompoundingFrequency.YEARLY, CompoundingFrequency.ANNIVERSARY -> "वार्षिक"
    }
} else {
    stringResource(compoundingLabel(freq))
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
