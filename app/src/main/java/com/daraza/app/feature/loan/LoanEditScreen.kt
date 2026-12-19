package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.LoanType
import com.daraza.app.ui.components.AmountField
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.asString
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter

@Composable
fun LoanEditRoute(loanId: String, onBack: () -> Unit, onChangeRate: () -> Unit, onSaved: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: LoanEditViewModel = viewModel(factory = LoanEditViewModel.factory(loanId, container.portfolioRepository, container.loanRepository, container.clock))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val saved = stringResource(R.string.loan_updated)
    LaunchedEffect(state.savedLoanId) {
        if (state.savedLoanId != null) { snackbar(saved); viewModel.onEvent(LoanEditEvent.SavedHandled); onSaved() }
    }
    LoanEditScreen(state, viewModel::onEvent, onBack, onChangeRate)
}

@Composable
fun LoanEditScreen(state: LoanEditUiState, onEvent: (LoanEditEvent) -> Unit, onBack: () -> Unit, onChangeRate: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        ScreenTopBar(title = stringResource(R.string.edit_loan_title), onBack = onBack)
        when {
            state.isLoading -> LoadingView()
            state.notFound -> MessageView(stringResource(R.string.loan_not_found_title), stringResource(R.string.loan_not_found_body))
            !state.canEdit -> MessageView(stringResource(R.string.edit_not_allowed_title), stringResource(R.string.edit_not_allowed_body))
            else -> {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    Text(state.borrowerName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    HintCard(stringResource(if (state.termsLocked) R.string.terms_locked_hint else R.string.terms_editable_hint))
                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                            if (state.termsLocked) {
                                Text(stringResource(R.string.label_amount_lent) + ": " + CurrencyFormatter.formatInr(state.originalPrincipal?.amountInPaise ?: 0), style = MaterialTheme.typography.bodyLarge)
                                if (state.loanType == LoanType.FIXED_TERM && state.originalMaturity != null) {
                                    Text(stringResource(R.string.label_maturity_date) + ": " + DateFormatter.format(state.originalMaturity), style = MaterialTheme.typography.bodyLarge)
                                }
                            } else {
                                AmountField(
                                    value = state.amountText, onValueChange = { onEvent(LoanEditEvent.AmountChanged(it)) },
                                    label = stringResource(R.string.field_amount_lent), error = state.amountError.asString(),
                                )
                                if (state.loanType == LoanType.FIXED_TERM) {
                                    DateField(
                                        date = state.maturityDate, onDateChange = { onEvent(LoanEditEvent.MaturityChanged(it)) },
                                        label = stringResource(R.string.label_maturity_date), error = state.maturityError.asString(),
                                        minDate = state.lendingDate?.plusDays(1),
                                    )
                                }
                            }
                            DarazaTextField(
                                value = state.notes, onValueChange = { onEvent(LoanEditEvent.NotesChanged(it)) },
                                label = stringResource(R.string.field_notes), supportingText = stringResource(R.string.field_optional), singleLine = false, minLines = 3,
                            )
                        }
                    }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

                    Text(stringResource(R.string.rate_change_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onChangeRate, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab)) {
                        Text(stringResource(R.string.action_change_rate), style = MaterialTheme.typography.titleMedium)
                    }
                }
                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                Button(
                    onClick = { onEvent(LoanEditEvent.SaveClicked) }, enabled = !state.isSaving,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth().padding(Spacing.screenHorizontal).heightIn(min = Size.fab),
                ) { Text(stringResource(R.string.action_save), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
    if (state.showConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_edit_title),
            confirmLabel = stringResource(R.string.action_confirm_save),
            onConfirm = { onEvent(LoanEditEvent.ConfirmSave) },
            onDismiss = { onEvent(LoanEditEvent.DismissConfirm) },
            isBusy = state.isSaving,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                state.newPrincipal?.let {
                    Text(stringResource(R.string.confirm_edit_amount, CurrencyFormatter.formatInr(state.originalPrincipal?.amountInPaise ?: 0), CurrencyFormatter.formatInr(it.amountInPaise)), style = MaterialTheme.typography.bodyLarge)
                }
                if (state.loanType == LoanType.FIXED_TERM && state.maturityDate != state.originalMaturity) {
                    Text(stringResource(R.string.confirm_edit_maturity, state.originalMaturity?.let(DateFormatter::format).orEmpty(), state.maturityDate?.let(DateFormatter::format).orEmpty()), style = MaterialTheme.typography.bodyLarge)
                }
                Text(stringResource(R.string.confirm_edit_effect), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
