package com.daraza.app.feature.borrower

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.ChipRow
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme

@Composable
fun BorrowerListRoute(
    onOpenBorrower: (String) -> Unit,
    onAddBorrower: () -> Unit,
    onCreateLoan: () -> Unit,
) {
    val container = LocalAppContainer.current
    val viewModel: BorrowerListViewModel = viewModel(
        factory = BorrowerListViewModel.factory(container.portfolioRepository, container.todayTicker.today),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    BorrowerListScreen(state, viewModel::onEvent, onOpenBorrower, onAddBorrower, onCreateLoan)
}

/** The Ledger tab. */
@Composable
fun BorrowerListScreen(
    state: BorrowerListUiState,
    onEvent: (BorrowerListEvent) -> Unit,
    onOpenBorrower: (String) -> Unit,
    onAddBorrower: () -> Unit,
    onCreateLoan: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.padding(start = Spacing.screenHorizontal, end = Spacing.screenHorizontal, top = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.ledger_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    TextButton(onClick = onAddBorrower) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(stringResource(R.string.action_add_borrower), modifier = Modifier.padding(start = Spacing.xxs))
                    }
                }
                if (state.hasAnyBorrowers) {
                    SearchField(state.query.search) { onEvent(BorrowerListEvent.SearchChanged(it)) }
                    ChipRow(
                        options = LoanFilter.entries,
                        selected = state.query.loanFilter,
                        label = { stringResource(filterLabel(it)) },
                        onSelected = { onEvent(BorrowerListEvent.FilterSelected(it)) },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                        ChipRow(
                            options = BorrowerSort.entries,
                            selected = state.query.sort,
                            label = { stringResource(if (it == BorrowerSort.NAME) R.string.sort_name else R.string.sort_outstanding) },
                            onSelected = { onEvent(BorrowerListEvent.SortSelected(it)) },
                            modifier = Modifier.weight(1f),
                        )
                        FilterChip(
                            selected = state.query.showArchived,
                            onClick = { onEvent(BorrowerListEvent.ShowArchivedChanged(!state.query.showArchived)) },
                            label = { Text(stringResource(R.string.filter_archived, state.archivedCount)) },
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when {
                    state.isLoading -> LoadingView()
                    state.hasError -> MessageView(stringResource(R.string.error_generic_title), stringResource(R.string.error_load_data))
                    !state.hasAnyBorrowers -> EmptyBorrowers(onAddBorrower)
                    state.items.isEmpty() -> MessageView(
                        stringResource(R.string.ledger_no_match_title),
                        stringResource(if (state.query.showArchived) R.string.ledger_no_archived else R.string.ledger_no_match_body),
                    )
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = Spacing.screenHorizontal, end = Spacing.screenHorizontal,
                            top = Spacing.md, bottom = Spacing.xxl + Spacing.xxl,
                        ),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        // Keyed by the borrower's stable id so rows keep their place as balances change.
                        items(items = state.items, key = { it.borrower.id }) { BorrowerRow(it) { onOpenBorrower(it.borrower.id) } }
                    }
                }
            }
        }

        if (state.hasAnyBorrowers) {
            val addLoanLabel = stringResource(R.string.ledger_add_loan)
            ExtendedFloatingActionButton(
                onClick = onCreateLoan,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.ledger_add_loan)) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                // The extended FAB does not expose its text to accessibility services, so label it explicitly (TalkBack read nothing).
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.md)
                    .semantics { contentDescription = addLoanLabel },
            )
        }
    }
}

private fun filterLabel(filter: LoanFilter): Int = when (filter) {
    LoanFilter.ALL -> R.string.filter_all
    LoanFilter.ACTIVE -> R.string.filter_active
    LoanFilter.OVERDUE -> R.string.filter_overdue
    LoanFilter.SETTLED -> R.string.filter_settled
    LoanFilter.OPEN_ENDED -> R.string.filter_open_ended
    LoanFilter.FIXED_TERM -> R.string.filter_fixed_term
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().testTag("borrower-search"),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.ledger_search_placeholder)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.ledger_search_clear_cd))
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = MaterialTheme.shapes.large,
    )
}

@Composable
private fun EmptyBorrowers(onAddBorrower: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.CenterVertically),
    ) {
        EmptyState(
            icon = painterResource(R.drawable.ic_nav_ledger),
            title = stringResource(R.string.ledger_empty_title),
            message = stringResource(R.string.ledger_empty_body),
        )
        Button(onClick = onAddBorrower) { Text(stringResource(R.string.action_add_first_borrower)) }
    }
}

@Composable
fun BorrowerRow(summary: BorrowerSummary, onClick: () -> Unit) {
    DarazaCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(summary.borrower.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                summary.borrower.phoneNumber?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text = pluralStringResource(R.plurals.active_loans_count, summary.openLoanCount, summary.openLoanCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BorrowerStatusChip(summary.status())
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(stringResource(R.string.label_outstanding), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AmountText(money = summary.totalOutstanding, style = AmountTextStyle.Compact)
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BorrowerListEmptyPreview() {
    DarazaTheme(darkTheme = false) { BorrowerListScreen(BorrowerListUiState(isLoading = false), {}, {}, {}, {}) }
}
