package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.DateFormatter

@Composable
fun TransactionHistoryRoute(loanId: String, onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: TransactionHistoryViewModel = viewModel(factory = TransactionHistoryViewModel.factory(container.loanRepository, loanId))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TransactionHistoryScreen(state, viewModel::setShowInterestEntries, onBack)
}

@Composable
fun TransactionHistoryScreen(state: TransactionHistoryUiState, onShowInterest: (Boolean) -> Unit, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.transaction_history_title), onBack = onBack)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text(stringResource(R.string.show_interest_entries), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = state.showInterestEntries, onCheckedChange = onShowInterest)
        }
        when {
            state.isLoading -> LoadingView()
            state.items.isEmpty() -> EmptyState(painterResource(R.drawable.ic_nav_ledger), stringResource(R.string.transactions_empty_title), stringResource(R.string.transactions_empty_body), Modifier.fillMaxWidth())
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(items = state.items, key = { it.id }) { TransactionRow(it) }
            }
        }
    }
}

@Composable
private fun TransactionRow(t: FinancialTransaction) {
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.titleMedium)
                Text(t.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.tx_dates, DateFormatter.format(t.effectiveDate), DateFormatter.format(t.recordedAt)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (t.type != TransactionType.LOAN_SETTLED && t.type != TransactionType.INTEREST_RATE_CHANGED) {
                AmountText(t.amount, style = AmountTextStyle.Compact)
            }
        }
    }
}
