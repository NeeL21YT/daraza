package com.daraza.app.feature.loan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.finance.EstimateHorizon
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.feature.common.descRes
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountField
import com.daraza.app.ui.components.ChoiceGroup
import com.daraza.app.ui.components.ChoiceRow
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StepHeader
import com.daraza.app.ui.components.SummaryPreviewBox
import com.daraza.app.ui.components.asString
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter

@Composable
fun CreateLoanRoute(initialBorrowerId: String?, onClose: () -> Unit, onCreated: (String) -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: CreateLoanViewModel = viewModel(
        factory = CreateLoanViewModel.factory(container.borrowerRepository, container.loanRepository, container.clock, initialBorrowerId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val createdMessage = stringResource(R.string.loan_created)
    LaunchedEffect(state.createdLoanId) {
        state.createdLoanId?.let { id ->
            snackbar(createdMessage)
            viewModel.onEvent(CreateLoanEvent.CreatedHandled)
            onCreated(id)
        }
    }
    BackHandler { if (!viewModel.onBackPressed()) onClose() }
    CreateLoanScreen(state, viewModel::onEvent, onClose = { if (!viewModel.onBackPressed()) onClose() })
}

@Composable
fun CreateLoanScreen(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit, onClose: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        ScreenTopBar(title = stringResource(R.string.create_loan_title), onBack = onClose)
        Column(modifier = Modifier.padding(horizontal = Spacing.screenHorizontal)) {
            StepHeader(state.step.number, LoanStep.total, stringResource(stepTitle(state.step)))
        }
        Box(modifier = Modifier.weight(1f)) {
            when (state.step) {
                LoanStep.BORROWER -> BorrowerStep(state, onEvent)
                else -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    when (state.step) {
                        LoanStep.AMOUNT -> AmountStep(state, onEvent)
                        LoanStep.TYPE -> TypeStep(state, onEvent)
                        LoanStep.INTEREST -> InterestStep(state, onEvent)
                        LoanStep.REPAYMENT -> RepaymentStep(state, onEvent)
                        LoanStep.REVIEW -> ReviewStep(state, onEvent)
                        LoanStep.BORROWER -> Unit
                    }
                }
            }
        }
        NavigationBar(state, onEvent)
    }
    state.addBorrower?.let { AddBorrowerDialog(it, onEvent) }
    if (state.showConfirm) ConfirmCreateDialog(state, onEvent)
}

private fun stepTitle(step: LoanStep): Int = when (step) {
    LoanStep.BORROWER -> R.string.step_borrower
    LoanStep.AMOUNT -> R.string.step_amount
    LoanStep.TYPE -> R.string.step_type
    LoanStep.INTEREST -> R.string.step_interest
    LoanStep.REPAYMENT -> R.string.step_repayment
    LoanStep.REVIEW -> R.string.step_review
}

@Composable
private fun NavigationBar(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (state.step != LoanStep.BORROWER) {
            OutlinedButton(
                onClick = { onEvent(CreateLoanEvent.Previous) },
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_back), textAlign = TextAlign.Center)
            }
        }
        if (state.step == LoanStep.REVIEW) {
            Button(
                onClick = { onEvent(CreateLoanEvent.CreateClicked) },
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_review_create), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        } else {
            Button(
                onClick = { onEvent(CreateLoanEvent.Next) },
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_next), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

// ============================================================ 1. borrower
@Composable
private fun BorrowerStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    val ext = DarazaTheme.colors
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = Spacing.screenHorizontal), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.step_borrower_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = state.borrowerQuery,
            onValueChange = { onEvent(CreateLoanEvent.BorrowerQueryChanged(it)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.ledger_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(),
            shape = RoundedCornerShape(50),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedBorderColor = ext.hairlineBorder,
            ),
        )
        OutlinedButton(
            onClick = { onEvent(CreateLoanEvent.AddBorrowerClicked) },
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text(stringResource(R.string.action_add_new_borrower), modifier = Modifier.padding(start = Spacing.xs))
        }
        state.borrowerError.asString()?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        val visible = state.visibleBorrowers
        if (visible.isEmpty()) {
            Text(
                stringResource(if (state.borrowers.isEmpty()) R.string.create_no_borrowers else R.string.ledger_no_match_body),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(Spacing.xs), contentPadding = PaddingValues(bottom = Spacing.md)) {
            items(items = visible, key = { it.id }) { b ->
                val selected = state.selectedBorrower?.id == b.id
                DarazaCard(
                    onClick = { onEvent(CreateLoanEvent.BorrowerSelected(b)) },
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = if (selected) ext.mintTile else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else ext.hairlineBorder),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        InitialAvatar(b.name, size = 42.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(b.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            b.phoneNumber?.let { phone ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Filled.Phone, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (selected) {
                            Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.borrower_selected), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddBorrowerDialog(dialog: AddBorrowerDialogState, onEvent: (CreateLoanEvent) -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!dialog.isSaving) onEvent(CreateLoanEvent.NewBorrowerDismiss) },
        title = { Text(stringResource(R.string.borrower_add_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.add_borrower_inline_hint), style = MaterialTheme.typography.bodyMedium)
                DarazaTextField(
                    value = dialog.name, onValueChange = { onEvent(CreateLoanEvent.NewBorrowerNameChanged(it)) },
                    label = stringResource(R.string.field_full_name), error = dialog.nameError.asString(),
                )
                DarazaTextField(
                    value = dialog.phone, onValueChange = { onEvent(CreateLoanEvent.NewBorrowerPhoneChanged(it)) },
                    label = stringResource(R.string.field_phone), keyboardType = KeyboardType.Phone,
                    supportingText = stringResource(R.string.field_optional), error = dialog.phoneError.asString(),
                )
                dialog.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { onEvent(CreateLoanEvent.NewBorrowerSave) }, enabled = !dialog.isSaving) {
                if (dialog.isSaving) CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = { onEvent(CreateLoanEvent.NewBorrowerDismiss) }, enabled = !dialog.isSaving) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ============================================================ 2. amount
@Composable
private fun AmountStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    state.selectedBorrower?.let { borrower ->
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = DarazaTheme.colors.mintTile,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                InitialAvatar(borrower.name, size = 32.dp)
                Text(
                    stringResource(R.string.lending_to, borrower.name),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = DarazaTheme.colors.onMintTile,
                )
            }
        }
    }
    AmountField(
        value = state.amountText, onValueChange = { onEvent(CreateLoanEvent.AmountChanged(it)) },
        label = stringResource(R.string.field_amount_lent), error = state.amountError.asString(),
    )
    DateField(
        date = state.lendingDate, onDateChange = { onEvent(CreateLoanEvent.LendingDateChanged(it)) },
        label = stringResource(R.string.label_lending_date), error = state.dateError.asString(),
        supportingText = stringResource(R.string.lending_date_help), maxDate = state.today,
    )
}

// ============================================================ 3. type
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TypeStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
        ChoiceGroup {
            LoanType.entries.sortedBy { if (it == LoanType.FIXED_TERM) 0 else 1 }.forEach { type ->
                ChoiceRow(type, stringResource(type.labelRes()), stringResource(type.descRes()), state.loanType) { onEvent(CreateLoanEvent.LoanTypeChanged(it)) }
            }
        }
    }
    if (state.loanType == LoanType.FIXED_TERM) {
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                DateField(
                    date = state.maturityDate, onDateChange = { onEvent(CreateLoanEvent.MaturityChanged(it)) },
                    label = stringResource(R.string.label_maturity_date), error = state.maturityError.asString(),
                    supportingText = stringResource(R.string.maturity_help), minDate = state.lendingDate.plusDays(1),
                )
                Text(stringResource(R.string.maturity_quick), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    listOf(1L to R.string.quick_1_month, 3L to R.string.quick_3_months, 6L to R.string.quick_6_months, 12L to R.string.quick_1_year).forEach { (months, label) ->
                        AssistChip(onClick = { onEvent(CreateLoanEvent.MaturityAfterMonths(months)) }, label = { Text(stringResource(label), maxLines = 1) })
                    }
                }
            }
        }
    } else {
        HintCard(stringResource(R.string.open_ended_hint))
    }
}

// ============================================================ 4. interest
@Composable
private fun InterestStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    SectionHeader(stringResource(R.string.section_interest_kind))
    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
        ChoiceGroup {
            InterestCalculationType.entries.forEach { type ->
                ChoiceRow(type, stringResource(type.labelRes()), stringResource(type.descRes()), state.calculationType) { onEvent(CreateLoanEvent.CalculationTypeChanged(it)) }
            }
        }
    }

    SectionHeader(stringResource(R.string.section_interest_rate))
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            DarazaTextField(
                value = state.rateText, onValueChange = { onEvent(CreateLoanEvent.RateChanged(it)) },
                label = stringResource(R.string.field_rate_percent), keyboardType = KeyboardType.Decimal,
                error = state.rateError.asString(), supportingText = stringResource(R.string.rate_help),
            )
            Text(stringResource(R.string.rate_period_question), style = MaterialTheme.typography.titleSmall)
            ChoiceGroup {
                InterestRatePeriod.entries.forEach { p ->
                    ChoiceRow(p, stringResource(p.labelRes()), null, state.ratePeriod) { onEvent(CreateLoanEvent.RatePeriodChanged(it)) }
                }
            }
            if (state.ratePeriod == InterestRatePeriod.CUSTOM) {
                DarazaTextField(
                    value = state.customDaysText, onValueChange = { onEvent(CreateLoanEvent.CustomDaysChanged(it)) },
                    label = stringResource(R.string.field_custom_days), keyboardType = KeyboardType.Number,
                    error = state.customDaysError.asString(), supportingText = stringResource(R.string.custom_days_help),
                )
            }
        }
    }

    if (state.calculationType == InterestCalculationType.COMPOUND) {
        SectionHeader(stringResource(R.string.section_compounding))
        HintCard(stringResource(R.string.compounding_hint))
        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
            ChoiceGroup {
                listOf(
                    CompoundingFrequency.DAILY, CompoundingFrequency.WEEKLY, CompoundingFrequency.MONTHLY,
                    CompoundingFrequency.QUARTERLY, CompoundingFrequency.HALF_YEARLY, CompoundingFrequency.YEARLY,
                ).forEach { f ->
                    ChoiceRow(f, stringResource(f.labelRes()), null, state.compounding) { onEvent(CreateLoanEvent.CompoundingChanged(it)) }
                }
            }
        }
    }

    SectionHeader(stringResource(R.string.section_day_counting))
    HintCard(stringResource(R.string.day_count_hint))
    val recommended = InterestConfiguration.defaultDayCountFor(state.ratePeriod)
    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
        ChoiceGroup {
            DayCountConvention.entries.forEach { c ->
                val title = stringResource(c.labelRes()) + if (c == recommended) stringResource(R.string.recommended_suffix) else ""
                ChoiceRow(c, title, stringResource(c.descRes()), state.dayCount) { onEvent(CreateLoanEvent.DayCountChanged(it)) }
            }
        }
    }

    if (state.loanType == LoanType.FIXED_TERM) {
        SectionHeader(stringResource(R.string.section_overdue))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.overdue_toggle), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.overdue_toggle_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = state.overdueEnabled, onCheckedChange = { onEvent(CreateLoanEvent.OverdueEnabledChanged(it)) })
                }
                if (state.overdueEnabled) {
                    DarazaTextField(
                        value = state.overdueRateText, onValueChange = { onEvent(CreateLoanEvent.OverdueRateChanged(it)) },
                        label = stringResource(R.string.field_overdue_rate), keyboardType = KeyboardType.Decimal,
                        error = state.overdueRateError.asString(), supportingText = stringResource(R.string.overdue_rate_help),
                    )
                }
            }
        }
    }
}

// ============================================================ 5. repayment allocation
@Composable
private fun RepaymentStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    HintCard(stringResource(R.string.allocation_hint))
    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
        ChoiceGroup {
            RepaymentAllocation.entries.forEach { a ->
                val title = stringResource(a.labelRes()) + if (a == RepaymentAllocation.INTEREST_FIRST) stringResource(R.string.recommended_suffix) else ""
                ChoiceRow(a, title, stringResource(a.descRes()), state.allocation) { onEvent(CreateLoanEvent.AllocationChanged(it)) }
            }
        }
    }
}

// ============================================================ 6. review
@Composable
private fun ReviewStep(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    val config = state.toReviewConfiguration()
    SummaryPreviewBox(
        title = stringResource(R.string.step_review),
        icon = painterResource(R.drawable.ic_receipt),
    ) {
        if (config != null) {
            LoanTermsSummary(
                borrowerName = state.selectedBorrower?.name, principal = state.principal, lendingDate = state.lendingDate,
                loanType = state.loanType, maturityDate = state.maturityDate, configuration = config,
            )
        }
    }
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.estimate_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.estimate_disclaimer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Spacing.xs))
        when {
            state.estimateError != null -> Text(state.estimateError, color = MaterialTheme.colorScheme.error)
            state.estimate.isEmpty() -> Text(stringResource(R.string.estimate_unavailable))
            else -> state.estimate.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                Column(modifier = Modifier.padding(vertical = Spacing.xs)) {
                    Text(stringResource(horizonLabel(p.horizon), DateFormatter.format(p.date)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        stringResource(R.string.estimate_line, CurrencyFormatter.formatInr(p.interest.amountInPaise), CurrencyFormatter.formatInr(p.totalOutstanding.amountInPaise)),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
    DarazaTextField(
        value = state.notes, onValueChange = { onEvent(CreateLoanEvent.NotesChanged(it)) },
        label = stringResource(R.string.field_notes), supportingText = stringResource(R.string.field_optional), singleLine = false, minLines = 2,
    )
}

private fun horizonLabel(h: EstimateHorizon): Int = when (h) {
    EstimateHorizon.AT_MATURITY -> R.string.estimate_at_maturity
    EstimateHorizon.AFTER_1_MONTH -> R.string.estimate_1_month
    EstimateHorizon.AFTER_3_MONTHS -> R.string.estimate_3_months
    EstimateHorizon.AFTER_1_YEAR -> R.string.estimate_1_year
}

/** The configuration as the review shows it (the same one that will be saved). */
private fun CreateLoanUiState.toReviewConfiguration(): InterestConfiguration? {
    val rate = rateText.trim().trimEnd('.').takeIf { it.isNotEmpty() }?.toBigDecimalOrNull() ?: return null
    val compound = calculationType == InterestCalculationType.COMPOUND
    val overdueOn = overdueEnabled && loanType == LoanType.FIXED_TERM
    return InterestConfiguration(
        id = CreateLoanViewModel.DRAFT_CONFIGURATION_ID, calculationType = calculationType, rate = rate, ratePeriod = ratePeriod,
        customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) customDaysText.toIntOrNull() else null,
        dayCountConvention = dayCount, compoundingFrequency = if (compound) compounding else CompoundingFrequency.NONE,
        repaymentAllocation = allocation, overdueRateEnabled = overdueOn,
        overdueRate = if (overdueOn) overdueRateText.trim().trimEnd('.').toBigDecimalOrNull() else null,
        effectiveDate = lendingDate, createdAt = java.time.Instant.EPOCH,
    )
}

// ============================================================ 7. confirmation
@Composable
private fun ConfirmCreateDialog(state: CreateLoanUiState, onEvent: (CreateLoanEvent) -> Unit) {
    ConfirmDialog(
        title = stringResource(R.string.create_confirm_title),
        confirmLabel = stringResource(R.string.action_create_loan),
        onConfirm = { onEvent(CreateLoanEvent.ConfirmCreate) },
        onDismiss = { onEvent(CreateLoanEvent.DismissConfirm) },
        isBusy = state.isSubmitting,
        error = state.submitError,
    ) {
        Text(
            stringResource(R.string.create_confirm_body, CurrencyFormatter.formatInr(state.principal?.amountInPaise ?: 0), state.selectedBorrower?.name.orEmpty()),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
