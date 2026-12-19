package com.daraza.app.feature.borrower

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.LoanRow
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.ShareFormatDialog
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.ShareCardRow
import com.daraza.app.util.ShareCardSpec
import com.daraza.app.util.SummaryShareHelper
import com.daraza.app.util.formatInr
import java.time.LocalDate

private enum class BorrowerDetailTab(val labelRes: Int) {
    OVERVIEW(R.string.borrower_tab_overview),
    LOANS(R.string.borrower_tab_loans),
    TRANSACTIONS(R.string.borrower_tab_activity),
}

@Composable
fun BorrowerDetailsRoute(
    borrowerId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
) {
    val container = LocalAppContainer.current
    val viewModel: BorrowerDetailsViewModel = viewModel(
        factory = BorrowerDetailsViewModel.factory(container.portfolioRepository, container.borrowerRepository, borrowerId, container.todayTicker.today),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(state.error) { state.error?.let { snackbar(it); viewModel.onEvent(BorrowerDetailsEvent.ErrorShown) } }
    BorrowerDetailsScreen(state, viewModel::onEvent, onBack, onEdit, onAddLoan, onOpenLoan, snackbar)
}

@Composable
fun BorrowerDetailsScreen(
    state: BorrowerDetailsUiState,
    onEvent: (BorrowerDetailsEvent) -> Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
    onShowMessage: (String) -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title = state.summary?.borrower?.name ?: stringResource(R.string.borrower_title),
            onBack = onBack,
            actions = {
                if (state.summary != null) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(Size.minTouchTarget)) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                    }
                }
            },
        )
        val summary = state.summary
        when {
            state.isLoading -> LoadingView()
            summary == null -> MessageView(stringResource(R.string.borrower_not_found_title), stringResource(R.string.borrower_not_found_body))
            else -> Content(summary, state, onEvent, onEdit, onAddLoan, onOpenLoan, onShowMessage)
        }
    }
    if (state.showArchiveConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.archive_confirm_title),
            confirmLabel = stringResource(R.string.action_archive),
            onConfirm = { onEvent(BorrowerDetailsEvent.ArchiveConfirmed) },
            onDismiss = { onEvent(BorrowerDetailsEvent.ArchiveDismissed) },
            isBusy = state.isWorking,
        ) { Text(stringResource(R.string.archive_confirm_body), style = MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
private fun Content(
    summary: BorrowerSummary,
    state: BorrowerDetailsUiState,
    onEvent: (BorrowerDetailsEvent) -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val borrower = summary.borrower
    val context = LocalContext.current
    val ext = DarazaTheme.colors
    var selectedTab by remember { mutableStateOf(BorrowerDetailTab.OVERVIEW) }
    var showSharePicker by remember { mutableStateOf(false) }
    val noAppMsg = stringResource(R.string.borrower_no_app_for_action)
    val shareSubject = stringResource(R.string.borrower_share_subject, borrower.name)
    val shareBody = stringResource(
        R.string.borrower_share_body,
        borrower.name,
        CurrencyFormatter.formatInr(summary.totalLent.amountInPaise),
        CurrencyFormatter.formatInr(summary.totalRepaid.amountInPaise),
        CurrencyFormatter.formatInr(summary.totalOutstanding.amountInPaise),
        summary.openLoanCount,
    )
    val asOfDate = summary.loans.firstOrNull()?.balance?.asOfDate ?: LocalDate.now()
    val shareSpec = ShareCardSpec(
        brandTitle = stringResource(R.string.app_name),
        headerTitle = borrower.name,
        headerSubtitle = borrower.phoneNumber,
        highlightLabel = stringResource(R.string.label_total_outstanding),
        highlightValue = CurrencyFormatter.formatInr(summary.totalOutstanding.amountInPaise),
        rows = listOf(
            ShareCardRow(stringResource(R.string.label_total_lent), CurrencyFormatter.formatInr(summary.totalLent.amountInPaise)),
            ShareCardRow(stringResource(R.string.label_repayments_received), CurrencyFormatter.formatInr(summary.totalRepaid.amountInPaise)),
            ShareCardRow(stringResource(R.string.label_active_loans), pluralStringResource(R.plurals.loans_count, summary.openLoanCount, summary.openLoanCount)),
            ShareCardRow(stringResource(R.string.label_settled_loans), pluralStringResource(R.plurals.loans_count, summary.settledLoanCount, summary.settledLoanCount)),
        ),
        footer = "${stringResource(R.string.share_card_footer)} · ${stringResource(R.string.share_card_as_of, DateFormatter.format(asOfDate))}",
        subject = shareSubject,
        plainTextBody = shareBody,
    )

    if (showSharePicker) {
        ShareFormatDialog(
            onShareImage = { SummaryShareHelper.shareAsImage(context, shareSpec, shareSubject, noAppMsg, onShowMessage) },
            onShareText = { SummaryShareHelper.shareAsText(context, shareSpec, shareSubject, noAppMsg, onShowMessage) },
            onDismiss = { showSharePicker = false },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "hero") {
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    InitialAvatar(borrower.name, size = 56.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                        Text(borrower.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        borrower.phoneNumber?.let {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.Filled.Phone, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        BorrowerStatusChip(summary.status())
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    borrower.phoneNumber?.let { phone ->
                        QuickContactChip(
                            icon = rememberVectorPainter(Icons.Filled.Phone),
                            label = stringResource(R.string.borrower_call_action),
                            onClick = { launchExternal(context, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")), noAppMsg, onShowMessage) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        QuickContactChip(
                            icon = painterResource(R.drawable.ic_comment_sms),
                            label = stringResource(R.string.borrower_sms_action),
                            onClick = { launchExternal(context, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")), noAppMsg, onShowMessage) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    QuickContactChip(
                        icon = rememberVectorPainter(Icons.Filled.Share),
                        label = stringResource(R.string.borrower_share_action),
                        onClick = { showSharePicker = true },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }

        item(key = "tabs") {
            PillSegmentedTabs(
                options = BorrowerDetailTab.entries,
                selected = selectedTab,
                label = { stringResource(it.labelRes) },
                onSelected = { selectedTab = it },
            )
        }

        if (selectedTab == BorrowerDetailTab.OVERVIEW || selectedTab == BorrowerDetailTab.LOANS) {
            if (selectedTab == BorrowerDetailTab.OVERVIEW) {
                item(key = "money") {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            PastelStatTile(stringResource(R.string.label_total_lent), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                                AmountText(summary.totalLent, style = AmountTextStyle.Tile)
                            }
                            PastelStatTile(stringResource(R.string.label_repayments_received), Modifier.weight(1f).fillMaxHeight(), TileTone.TEAL) {
                                AmountText(summary.totalRepaid, style = AmountTextStyle.Tile)
                            }
                        }
                        PastelStatTile(stringResource(R.string.label_total_outstanding), Modifier.fillMaxWidth(), TileTone.AMBER) {
                            AmountText(summary.totalOutstanding, style = AmountTextStyle.Standard, color = ext.onAmberTile)
                        }
                        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                            ValueRow(
                                stringResource(R.string.label_active_loans),
                                pluralStringResource(R.plurals.loans_count, summary.openLoanCount, summary.openLoanCount),
                            )
                            HorizontalDivider(color = ext.hairlineBorder)
                            ValueRow(
                                stringResource(R.string.label_settled_loans),
                                pluralStringResource(R.plurals.loans_count, summary.settledLoanCount, summary.settledLoanCount),
                            )
                        }
                    }
                }

                item(key = "actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        if (!borrower.isArchived) {
                            Button(
                                onClick = onAddLoan,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(stringResource(R.string.action_add_loan), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = Spacing.xs))
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        ) {
                            OutlinedButton(
                                onClick = onEdit,
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
                            ) {
                                Text(stringResource(R.string.action_edit), textAlign = TextAlign.Center)
                            }
                            if (borrower.isArchived) {
                                OutlinedButton(
                                    onClick = { onEvent(BorrowerDetailsEvent.RestoreClicked) },
                                    enabled = !state.isWorking,
                                    shape = RoundedCornerShape(50),
                                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
                                ) { Text(stringResource(R.string.action_restore), textAlign = TextAlign.Center) }
                            } else {
                                OutlinedButton(
                                    onClick = { onEvent(BorrowerDetailsEvent.ArchiveClicked) },
                                    shape = RoundedCornerShape(50),
                                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
                                ) { Text(stringResource(R.string.action_archive), textAlign = TextAlign.Center) }
                            }
                        }
                    }
                }

                item(key = "contact") {
                    Column {
                        SectionHeader(stringResource(R.string.section_contact))
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            val rows = listOfNotNull(
                                borrower.phoneNumber?.let { Triple(R.string.field_phone, it, Icons.Filled.Phone) },
                                borrower.email?.let { Triple(R.string.field_email, it, Icons.Filled.Email) },
                                borrower.address?.let { Triple(R.string.field_address, it, Icons.Filled.LocationOn) },
                                borrower.notes?.let { Triple(R.string.field_notes, it, Icons.Filled.Info) },
                            )
                            if (rows.isEmpty()) {
                                Text(stringResource(R.string.contact_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                rows.forEachIndexed { i, (label, value, icon) ->
                                    if (i > 0) HorizontalDivider(color = ext.hairlineBorder)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TintedCircleIcon(
                                            icon = rememberVectorPainter(icon),
                                            containerColor = ext.mintTile,
                                            contentColor = ext.onMintTile,
                                            size = 34.dp,
                                            iconSize = 16.dp,
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (!borrower.isArchived) {
                item(key = "loans-tab-cta") {
                    Button(
                        onClick = onAddLoan,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.action_add_loan), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = Spacing.xs))
                    }
                }
            }

            item(key = "loans-header") { SectionHeader(stringResource(R.string.section_loan_history)) }
            if (summary.loans.isEmpty()) {
                item(key = "no-loans") {
                    Text(stringResource(R.string.loans_none_for_borrower), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                items(items = summary.loans, key = { it.loan.id }) { LoanRow(it) { onOpenLoan(it.loan.id) } }
            }
        } else {
            if (state.transactions.isEmpty()) {
                item(key = "no-activity") {
                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = painterResource(R.drawable.ic_nav_ledger),
                            title = stringResource(R.string.transactions_empty_title),
                            message = stringResource(R.string.borrower_activity_empty),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                items(items = state.transactions, key = { it.transaction.id }) { tx ->
                    BorrowerActivityRow(tx)
                }
            }
        }
    }
}

@Composable
private fun BorrowerActivityRow(item: ActivityItem) {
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
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TintedCircleIcon(painterResource(iconRes), containerColor = bg, contentColor = fg, size = 38.dp, iconSize = 18.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(DateFormatter.format(t.effectiveDate), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (t.type != TransactionType.LOAN_SETTLED && t.type != TransactionType.INTEREST_RATE_CHANGED) {
                val isInflow = t.type == TransactionType.REPAYMENT_RECEIVED
                val prefix = if (isInflow) "+" else "-"
                val color = if (isInflow) ext.incomeText else ext.expenseText
                Text("$prefix${t.amount.formatInr()}", style = AmountTextStyle.Compact, fontWeight = FontWeight.SemiBold, color = color)
            }
        }
    }
}

@Composable
private fun QuickContactChip(
    icon: Painter,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 42.dp),
        shape = RoundedCornerShape(50),
        color = DarazaTheme.colors.mintTile,
        contentColor = DarazaTheme.colors.onMintTile,
    ) {
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xxs, Alignment.CenterHorizontally),
        ) {
            Icon(painter = icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun launchExternal(context: Context, intent: Intent, fallback: String, onMessage: (String) -> Unit) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        onMessage(fallback)
    }
}
