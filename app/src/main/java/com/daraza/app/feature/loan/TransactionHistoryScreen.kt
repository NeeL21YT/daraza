package com.daraza.app.feature.loan

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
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

private enum class TxFilter(val labelRes: Int) {
    ALL(R.string.tx_filter_all),
    LOANS(R.string.tx_filter_loans),
    REPAYMENTS(R.string.tx_filter_repayments),
    OTHER(R.string.tx_filter_other),
}

@Composable
fun TransactionHistoryRoute(loanId: String, onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: TransactionHistoryViewModel = viewModel(factory = TransactionHistoryViewModel.factory(container.loanRepository, loanId))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TransactionHistoryScreen(state, viewModel::setShowInterestEntries, onBack)
}

@Composable
fun TransactionHistoryScreen(state: TransactionHistoryUiState, onShowInterest: (Boolean) -> Unit, onBack: () -> Unit) {
    var filter by remember { mutableStateOf(TxFilter.ALL) }
    var selectedTx by remember { mutableStateOf<FinancialTransaction?>(null) }

    val visibleItems = remember(state.items, filter) {
        when (filter) {
            TxFilter.ALL -> state.items
            TxFilter.LOANS -> state.items.filter { it.type == TransactionType.LOAN_CREATED }
            TxFilter.REPAYMENTS -> state.items.filter { it.type == TransactionType.REPAYMENT_RECEIVED }
            TxFilter.OTHER -> state.items.filter { it.type != TransactionType.LOAN_CREATED && it.type != TransactionType.REPAYMENT_RECEIVED }
        }
    }

    val lentSum = remember(state.items) {
        Money(state.items.filter { it.type == TransactionType.LOAN_CREATED }.sumOf { it.amount.amountInPaise }, Money.DEFAULT_CURRENCY)
    }
    val repaidSum = remember(state.items) {
        Money(state.items.filter { it.type == TransactionType.REPAYMENT_RECEIVED }.sumOf { it.amount.amountInPaise }, Money.DEFAULT_CURRENCY)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.transaction_history_title), onBack = onBack)
        Column(
            modifier = Modifier.padding(horizontal = Spacing.screenHorizontal),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            PillSegmentedTabs(
                options = TxFilter.entries,
                selected = filter,
                label = { stringResource(it.labelRes) },
                onSelected = { filter = it },
            )
            if (state.items.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    PastelStatTile(stringResource(R.string.total_principal_lent), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                        AmountText(lentSum, style = AmountTextStyle.Tile)
                    }
                    PastelStatTile(stringResource(R.string.total_repayments), Modifier.weight(1f).fillMaxHeight(), TileTone.TEAL) {
                        AmountText(repaidSum, style = AmountTextStyle.Tile)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(stringResource(R.string.show_interest_entries), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = state.showInterestEntries, onCheckedChange = onShowInterest)
            }
        }
        when {
            state.isLoading -> LoadingView()
            visibleItems.isEmpty() -> EmptyState(
                painterResource(R.drawable.ic_nav_ledger),
                stringResource(R.string.transactions_empty_title),
                stringResource(R.string.transactions_empty_body),
                Modifier.fillMaxWidth(),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(items = visibleItems, key = { it.id }) { tx ->
                    TransactionRow(tx, onClick = { selectedTx = tx })
                }
            }
        }
    }

    selectedTx?.let { tx ->
        TransactionDetailSheet(tx = tx, onDismiss = { selectedTx = null })
    }
}

@Composable
private fun TransactionRow(t: FinancialTransaction, onClick: () -> Unit) {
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
                Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(t.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.tx_dates, DateFormatter.format(t.effectiveDate), DateFormatter.format(t.recordedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
private fun TransactionDetailSheet(tx: FinancialTransaction, onDismiss: () -> Unit) {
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

    val shareText = "$typeLabel: ${tx.amount.formatInr()}\n${DateFormatter.format(tx.effectiveDate)}\n${tx.description}"
    val shareSpec = ShareCardSpec(
        brandTitle = stringResource(R.string.app_name),
        headerTitle = typeLabel,
        headerSubtitle = DateFormatter.format(tx.effectiveDate),
        highlightLabel = typeLabel,
        highlightValue = tx.amount.formatInr(),
        rows = listOfNotNull(
            ShareCardRow(stringResource(R.string.tx_type_label), typeLabel),
            ShareCardRow(stringResource(R.string.tx_effective_date), DateFormatter.format(tx.effectiveDate)),
            ShareCardRow(stringResource(R.string.tx_recorded_date), DateFormatter.format(tx.recordedAt)),
            tx.description.takeIf { it.isNotBlank() }?.let { ShareCardRow(stringResource(R.string.field_notes), it) },
        ),
        footer = stringResource(R.string.share_card_footer),
        subject = typeLabel,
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = bg,
                border = BorderStroke(1.dp, ext.hairlineBorder),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    TintedCircleIcon(
                        icon = painterResource(iconRes),
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = fg,
                        size = 44.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(typeLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AmountText(tx.amount, style = AmountTextStyle.Hero, color = fg)
                    }
                    StatusBadgePill(
                        text = stringResource(R.string.tx_status_completed),
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = fg,
                    )
                }
            }
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                SheetMetaRow(R.string.tx_type_label, typeLabel)
                HorizontalDivider(color = ext.hairlineBorder)
                SheetMetaRow(R.string.tx_effective_date, DateFormatter.format(tx.effectiveDate))
                HorizontalDivider(color = ext.hairlineBorder)
                SheetMetaRow(R.string.tx_recorded_date, DateFormatter.format(tx.recordedAt))
                if (tx.description.isNotBlank()) {
                    HorizontalDivider(color = ext.hairlineBorder)
                    SheetMetaRow(R.string.field_notes, tx.description)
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
private fun SheetMetaRow(labelRes: Int, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
