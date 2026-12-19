package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.feature.common.descRes
import com.daraza.app.feature.common.labelRes
import com.daraza.app.feature.common.rateText
import com.daraza.app.ui.components.ChoiceGroup
import com.daraza.app.ui.components.ChoiceRow
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.asString
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.DateFormatter
import java.math.BigDecimal

@Composable
fun RateChangeRoute(loanId: String, onBack: () -> Unit, onSaved: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: RateChangeViewModel = viewModel(factory = RateChangeViewModel.factory(loanId, container.portfolioRepository, container.loanRepository, container.clock))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val saved = stringResource(R.string.rate_changed)
    LaunchedEffect(state.saved) { if (state.saved) { snackbar(saved); viewModel.onEvent(RateChangeEvent.SavedHandled); onSaved() } }
    RateChangeScreen(state, viewModel::onEvent, onBack)
}

@Composable
fun RateChangeScreen(state: RateChangeUiState, onEvent: (RateChangeEvent) -> Unit, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        ScreenTopBar(title = stringResource(R.string.rate_change_title), onBack = onBack)
        when {
            state.isLoading -> LoadingView()
            state.notFound -> MessageView(stringResource(R.string.loan_not_found_title), stringResource(R.string.loan_not_found_body))
            state.blocked -> MessageView(stringResource(R.string.edit_not_allowed_title), stringResource(R.string.edit_not_allowed_body))
            else -> {
                val cur = state.current!!
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    Text(stringResource(R.string.rate_current, rateText(cur.rate, cur.ratePeriod, cur.customPeriodDays)), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    HintCard(stringResource(R.string.rate_change_hint))
                    DateField(
                        date = state.effectiveDate, onDateChange = { onEvent(RateChangeEvent.DateChanged(it)) },
                        label = stringResource(R.string.field_effective_date), error = state.dateError.asString(),
                        supportingText = stringResource(R.string.effective_date_help), minDate = state.minDate,
                    )
                    DarazaTextField(
                        value = state.rateText, onValueChange = { onEvent(RateChangeEvent.RateChanged(it)) },
                        label = stringResource(R.string.field_new_rate), keyboardType = KeyboardType.Decimal, error = state.rateError.asString(),
                    )
                    Text(stringResource(R.string.rate_period_question), style = MaterialTheme.typography.titleSmall)
                    ChoiceGroup {
                        InterestRatePeriod.entries.forEach { p -> ChoiceRow(p, stringResource(p.labelRes()), null, state.ratePeriod) { onEvent(RateChangeEvent.PeriodChanged(it)) } }
                    }
                    if (state.ratePeriod == InterestRatePeriod.CUSTOM) {
                        DarazaTextField(
                            value = state.customDaysText, onValueChange = { onEvent(RateChangeEvent.CustomDaysChanged(it)) },
                            label = stringResource(R.string.field_custom_days), keyboardType = KeyboardType.Number, error = state.customDaysError.asString(),
                        )
                    }
                    if (state.isFixedTerm) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            Text(stringResource(R.string.overdue_toggle), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Switch(checked = state.overdueEnabled, onCheckedChange = { onEvent(RateChangeEvent.OverdueEnabledChanged(it)) })
                        }
                        if (state.overdueEnabled) {
                            DarazaTextField(
                                value = state.overdueRateText, onValueChange = { onEvent(RateChangeEvent.OverdueRateChanged(it)) },
                                label = stringResource(R.string.field_overdue_rate), keyboardType = KeyboardType.Decimal, error = state.overdueError.asString(),
                            )
                        }
                    }
                    SectionHeader(stringResource(R.string.step_repayment))
                    ChoiceGroup {
                        RepaymentAllocation.entries.forEach { a -> ChoiceRow(a, stringResource(a.labelRes()), stringResource(a.descRes()), state.allocation) { onEvent(RateChangeEvent.AllocationChanged(it)) } }
                    }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                Button(
                    onClick = { onEvent(RateChangeEvent.SaveClicked) }, enabled = !state.isSaving,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth().padding(Spacing.screenHorizontal).heightIn(min = Size.fab),
                ) { Text(stringResource(R.string.action_review_change), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
    val date = state.effectiveDate
    if (state.showConfirm && date != null) {
        val newRate = rateText(BigDecimal(state.rateText.trim().trimEnd('.').ifEmpty { "0" }), state.ratePeriod, state.customDaysText.toIntOrNull())
        ConfirmDialog(
            title = stringResource(R.string.confirm_rate_title),
            confirmLabel = stringResource(R.string.action_apply_change),
            onConfirm = { onEvent(RateChangeEvent.ConfirmSave) },
            onDismiss = { onEvent(RateChangeEvent.DismissConfirm) },
            isBusy = state.isSaving,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.confirm_rate_before, DateFormatter.format(date.minusDays(1))), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.confirm_rate_after, DateFormatter.format(date), newRate), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.confirm_rate_history), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
