package com.daraza.app.feature.borrower

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ShareFormatDialog
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.ShareCardRow
import com.daraza.app.util.ShareCardSpec
import com.daraza.app.util.SummaryShareHelper
import com.daraza.app.util.formatInr
import java.time.LocalDate

private enum class LedgerMode(val labelRes: Int) {
    BORROWERS(R.string.ledger_mode_borrowers),
    TRANSACTIONS(R.string.ledger_mode_transactions),
}

private enum class LedgerTxFilter(val labelRes: Int) {
    ALL(R.string.tx_filter_all),
    LOANS(R.string.tx_filter_loans),
    REPAYMENTS(R.string.tx_filter_repayments),
    OTHER(R.string.tx_filter_other),
}

@Composable
fun BorrowerListRoute(
    onOpenBorrower: (String) -> Unit,
    onAddBorrower: () -> Unit,
    onCreateLoan: () -> Unit,
    onOpenCalendar: () -> Unit = {},
) {
    val container = LocalAppContainer.current
    val viewModel: BorrowerListViewModel = viewModel(
        factory = BorrowerListViewModel.factory(container.portfolioRepository, container.todayTicker.today),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    BorrowerListScreen(state, viewModel::onEvent, onOpenBorrower, onAddBorrower, onCreateLoan, onOpenCalendar)
}

/** The Ledger tab: clean switcher between Borrowers directory and Portfolio Transactions timeline. */
@Composable
fun BorrowerListScreen(
    state: BorrowerListUiState,
    onEvent: (BorrowerListEvent) -> Unit,
    onOpenBorrower: (String) -> Unit,
    onAddBorrower: () -> Unit,
    onCreateLoan: () -> Unit,
    onOpenCalendar: () -> Unit = {},
) {
    var mode by remember { mutableStateOf(LedgerMode.BORROWERS) }
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.padding(start = Spacing.screenHorizontal, end = Spacing.screenHorizontal, top = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.ledger_title),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.ledger_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = onAddBorrower,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.action_add_borrower), modifier = Modifier.padding(start = Spacing.xxs))
                    }
                    if (state.hasAnyBorrowers && mode == LedgerMode.BORROWERS) {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.ledger_sort_menu_cd))
                            }
                            LedgerFilterMenu(menuExpanded, state, { menuExpanded = false }, onEvent, onOpenCalendar)
                        }
                    }
                }

                if (state.hasAnyBorrowers) {
                    PillSegmentedTabs(
                        options = LedgerMode.entries,
                        selected = mode,
                        label = { stringResource(it.labelRes) },
                        onSelected = { mode = it },
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when {
                    state.isLoading -> LoadingView()
                    state.hasError -> MessageView(stringResource(R.string.error_generic_title), stringResource(R.string.error_load_data))
                    !state.hasAnyBorrowers -> EmptyBorrowers(onAddBorrower)
                    mode == LedgerMode.BORROWERS -> BorrowersTabContent(state, onEvent, onOpenBorrower)
                    else -> TransactionsTabContent(state)
                }
            }
        }

        if (state.hasAnyBorrowers) {
            val addLoanLabel = stringResource(R.string.ledger_add_loan)
            ExtendedFloatingActionButton(
                onClick = onCreateLoan,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.ledger_add_loan)) },
                shape = RoundedCornerShape(50),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.md)
                    .semantics { contentDescription = addLoanLabel },
            )
        }
    }
}

@Composable
private fun BorrowersTabContent(
    state: BorrowerListUiState,
    onEvent: (BorrowerListEvent) -> Unit,
    onOpenBorrower: (String) -> Unit,
) {
    val primaryFilters = listOf(LoanFilter.ALL, LoanFilter.ACTIVE, LoanFilter.OVERDUE, LoanFilter.SETTLED)
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            PillSegmentedTabs(
                options = primaryFilters,
                selected = if (state.query.loanFilter in primaryFilters) state.query.loanFilter else LoanFilter.ALL,
                label = { stringResource(filterLabel(it)) },
                onSelected = { onEvent(BorrowerListEvent.FilterSelected(it)) },
            )
            SearchField(state.query.search) { onEvent(BorrowerListEvent.SearchChanged(it)) }
        }
        if (state.items.isEmpty()) {
            MessageView(
                stringResource(R.string.ledger_no_match_title),
                stringResource(if (state.query.showArchived) R.string.ledger_no_archived else R.string.ledger_no_match_body),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.screenHorizontal,
                    end = Spacing.screenHorizontal,
                    top = Spacing.xxs,
                    bottom = Spacing.xxl + Spacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(items = state.items, key = { it.borrower.id }) { BorrowerRow(it) { onOpenBorrower(it.borrower.id) } }
            }
        }
    }
}

@Composable
private fun TransactionsTabContent(state: BorrowerListUiState) {
    var txFilter by remember { mutableStateOf(LedgerTxFilter.ALL) }
    var selectedItem by remember { mutableStateOf<ActivityItem?>(null) }
    val ext = DarazaTheme.colors

    val filtered = remember(state.transactions, txFilter) {
        when (txFilter) {
            LedgerTxFilter.ALL -> state.transactions
            LedgerTxFilter.LOANS -> state.transactions.filter { it.transaction.type == TransactionType.LOAN_CREATED }
            LedgerTxFilter.REPAYMENTS -> state.transactions.filter { it.transaction.type == TransactionType.REPAYMENT_RECEIVED }
            LedgerTxFilter.OTHER -> state.transactions.filter {
                it.transaction.type != TransactionType.LOAN_CREATED && it.transaction.type != TransactionType.REPAYMENT_RECEIVED
            }
        }
    }
    val grouped = remember(filtered) {
        filtered.sortedByDescending { it.transaction.effectiveDate }.groupBy { it.transaction.effectiveDate }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                PastelStatTile(stringResource(R.string.total_principal_lent), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                    AmountText(state.totalLent, style = AmountTextStyle.Tile)
                }
                PastelStatTile(stringResource(R.string.total_repayments), Modifier.weight(1f).fillMaxHeight(), TileTone.TEAL) {
                    AmountText(state.totalRepaid, style = AmountTextStyle.Tile)
                }
            }
            PastelStatTile(stringResource(R.string.label_outstanding), Modifier.fillMaxWidth(), TileTone.AMBER) {
                AmountText(state.totalOutstanding, style = AmountTextStyle.Standard, color = ext.onAmberTile)
            }
            PillSegmentedTabs(
                options = LedgerTxFilter.entries,
                selected = txFilter,
                label = { stringResource(it.labelRes) },
                onSelected = { txFilter = it },
            )
        }

        if (grouped.isEmpty()) {
            EmptyState(
                icon = painterResource(R.drawable.ic_nav_ledger),
                title = stringResource(R.string.transactions_empty_title),
                message = stringResource(R.string.transactions_empty_body),
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.lg),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.screenHorizontal,
                    end = Spacing.screenHorizontal,
                    bottom = Spacing.xxl + Spacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                grouped.forEach { (date, dayItems) ->
                    item(key = "header_$date") {
                        val dateText = DateFormatter.format(date)
                        val label = when (date) {
                            state.today -> stringResource(R.string.ledger_today_group, dateText)
                            state.today.minusDays(1) -> stringResource(R.string.ledger_yesterday_group, dateText)
                            else -> dateText
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Spacing.xs),
                        )
                    }
                    items(items = dayItems, key = { it.transaction.id }) { item ->
                        LedgerActivityCard(item) { selectedItem = item }
                    }
                }
            }
        }
    }

    selectedItem?.let { item ->
        LedgerActivityDetailSheet(
            item = item,
            loan = state.loansById[item.transaction.loanId],
            onDismiss = { selectedItem = null },
        )
    }
}

@Composable
private fun LedgerActivityCard(item: ActivityItem, onClick: () -> Unit) {
    val t = item.transaction
    val ext = DarazaTheme.colors
    val (iconRes, bg, fg) = when (t.type) {
        TransactionType.REPAYMENT_RECEIVED, TransactionType.LOAN_SETTLED ->
            Triple(R.drawable.ic_arrow_down, ext.mintTile, ext.onMintTile)
        TransactionType.LOAN_CREATED ->
            Triple(R.drawable.ic_arrow_up_right, ext.amberTile, ext.onAmberTile)
        else ->
            Triple(R.drawable.ic_percent, ext.tealTile, ext.onTealTile)
    }
    DarazaCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TintedCircleIcon(icon = painterResource(iconRes), containerColor = bg, contentColor = fg, size = 40.dp, iconSize = 18.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.borrowerName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (t.type != TransactionType.LOAN_SETTLED && t.type != TransactionType.INTEREST_RATE_CHANGED) {
                val isInflow = t.type == TransactionType.REPAYMENT_RECEIVED
                val prefix = if (isInflow) "+" else "-"
                val color = if (isInflow) ext.incomeText else ext.expenseText
                Text("$prefix${t.amount.formatInr()}", style = AmountTextStyle.Compact, fontWeight = FontWeight.SemiBold, color = color)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LedgerActivityDetailSheet(item: ActivityItem, loan: LoanSummary?, onDismiss: () -> Unit) {
    val tx = item.transaction
    val ext = DarazaTheme.colors
    val context = LocalContext.current
    val snackbar = com.daraza.app.core.common.LocalSnackbar.current
    var showSharePicker by remember { mutableStateOf(false) }
    val noAppMsg = stringResource(R.string.borrower_no_app_for_action)
    val typeLabel = stringResource(tx.type.labelRes())
    val (iconRes, bg, fg) = when (tx.type) {
        TransactionType.REPAYMENT_RECEIVED, TransactionType.LOAN_SETTLED ->
            Triple(R.drawable.ic_arrow_down, ext.mintTile, ext.onMintTile)
        TransactionType.LOAN_CREATED ->
            Triple(R.drawable.ic_arrow_up_right, ext.amberTile, ext.onAmberTile)
        else ->
            Triple(R.drawable.ic_percent, ext.tealTile, ext.onTealTile)
    }

    val shareText = "${item.borrowerName} · $typeLabel: ${tx.amount.formatInr()}\n${DateFormatter.format(tx.effectiveDate)}"
    val shareSpec = ShareCardSpec(
        brandTitle = stringResource(R.string.app_name),
        headerTitle = typeLabel,
        headerSubtitle = item.borrowerName,
        highlightLabel = typeLabel,
        highlightValue = tx.amount.formatInr(),
        rows = listOfNotNull(
            ShareCardRow(stringResource(R.string.field_full_name), item.borrowerName),
            ShareCardRow(stringResource(R.string.tx_effective_date), DateFormatter.format(tx.effectiveDate)),
            ShareCardRow(stringResource(R.string.tx_recorded_date), DateFormatter.format(tx.recordedAt)),
            tx.description.takeIf { it.isNotBlank() }?.let { ShareCardRow(stringResource(R.string.field_notes), it) },
        ),
        footer = stringResource(R.string.share_card_footer),
        subject = "$typeLabel · ${item.borrowerName}",
        plainTextBody = shareText,
    )

    if (showSharePicker) {
        ShareFormatDialog(
            onShareImage = { SummaryShareHelper.shareAsImage(context, shareSpec, typeLabel, noAppMsg, snackbar) },
            onShareText = { SummaryShareHelper.shareAsText(context, shareSpec, typeLabel, noAppMsg, snackbar) },
            onDismiss = { showSharePicker = false },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(stringResource(R.string.tx_details_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = bg) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    TintedCircleIcon(painterResource(iconRes), containerColor = MaterialTheme.colorScheme.surface, contentColor = fg, size = 44.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(typeLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AmountText(tx.amount, style = AmountTextStyle.Hero, color = fg)
                    }
                    StatusBadgePill(stringResource(R.string.tx_status_completed), MaterialTheme.colorScheme.surface, fg)
                }
            }
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                SheetRow(stringResource(R.string.field_full_name), item.borrowerName)
                HorizontalDivider(color = ext.hairlineBorder)
                SheetRow(stringResource(R.string.tx_effective_date), DateFormatter.format(tx.effectiveDate))
                if (tx.description.isNotBlank()) {
                    HorizontalDivider(color = ext.hairlineBorder)
                    SheetRow(stringResource(R.string.field_notes), tx.description)
                }
            }
            loan?.balance?.let { bal ->
                val repaidPaise = bal.totalRepayments.amountInPaise.coerceAtLeast(0L)
                val denom = kotlin.math.max(1L, repaidPaise + bal.totalOutstanding.amountInPaise.coerceAtLeast(0L))
                val progress = (repaidPaise.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                val pct = kotlin.math.round(progress * 100f).toInt()
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.loan_progress_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.loan_progress_label, pct), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs).height(8.dp).clip(RoundedCornerShape(50)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = ext.mintTile,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        PastelStatTile(stringResource(R.string.repayment_summary_repaid), Modifier.weight(1f), TileTone.MINT) {
                            AmountText(bal.totalRepayments, style = AmountTextStyle.Compact)
                        }
                        PastelStatTile(stringResource(R.string.repayment_summary_outstanding), Modifier.weight(1f), TileTone.AMBER) {
                            AmountText(bal.totalOutstanding, style = AmountTextStyle.Compact, color = ext.onAmberTile)
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = { showSharePicker = true },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
            ) {
                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.tx_share_receipt), modifier = Modifier.padding(start = Spacing.xs))
            }
        }
    }
}

@Composable
private fun SheetRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun LedgerFilterMenu(
    expanded: Boolean,
    state: BorrowerListUiState,
    onDismiss: () -> Unit,
    onEvent: (BorrowerListEvent) -> Unit,
    onOpenCalendar: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.calendar_tab_calendar)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_calendar), contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onOpenCalendar() },
        )
        HorizontalDivider()
        listOf(BorrowerSort.NAME to R.string.sort_name, BorrowerSort.OUTSTANDING to R.string.sort_outstanding).forEach { (sort, labelRes) ->
            DropdownMenuItem(
                text = { Text(stringResource(labelRes)) },
                trailingIcon = { if (state.query.sort == sort) Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) },
                onClick = { onEvent(BorrowerListEvent.SortSelected(sort)); onDismiss() },
            )
        }
        HorizontalDivider()
        listOf(LoanFilter.OPEN_ENDED, LoanFilter.FIXED_TERM).forEach { filter ->
            DropdownMenuItem(
                text = { Text(stringResource(filterLabel(filter))) },
                trailingIcon = { if (state.query.loanFilter == filter) Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) },
                onClick = {
                    onEvent(BorrowerListEvent.FilterSelected(if (state.query.loanFilter == filter) LoanFilter.ALL else filter))
                    onDismiss()
                },
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.filter_archived, state.archivedCount)) },
            trailingIcon = { if (state.query.showArchived) Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) },
            onClick = { onEvent(BorrowerListEvent.ShowArchivedChanged(!state.query.showArchived)); onDismiss() },
        )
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
        shape = RoundedCornerShape(50),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedBorderColor = DarazaTheme.colors.hairlineBorder,
        ),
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
        Button(onClick = onAddBorrower, shape = RoundedCornerShape(50)) { Text(stringResource(R.string.action_add_first_borrower)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BorrowerRow(summary: BorrowerSummary, onClick: () -> Unit) {
    DarazaCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            InitialAvatar(name = summary.borrower.name, size = 44.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        text = summary.borrower.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    AmountText(money = summary.totalOutstanding, style = AmountTextStyle.Compact)
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    BorrowerStatusChip(summary.status())
                    Text(
                        text = pluralStringResource(R.plurals.active_loans_count, summary.openLoanCount, summary.openLoanCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    summary.borrower.phoneNumber?.let { phone ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.Phone, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BorrowerListEmptyPreview() {
    DarazaTheme(darkTheme = false) { BorrowerListScreen(BorrowerListUiState(isLoading = false), {}, {}, {}, {}) }
}
