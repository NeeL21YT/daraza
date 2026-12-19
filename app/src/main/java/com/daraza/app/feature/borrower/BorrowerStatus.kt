package com.daraza.app.feature.borrower

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.daraza.app.R
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.theme.DarazaTheme

/** One word describing where a borrower stands. Shown as text, never colour alone. */
enum class BorrowerStatus(@StringRes val labelRes: Int) {
    ARCHIVED(R.string.borrower_status_archived),
    OVERDUE(R.string.borrower_status_overdue),
    ACTIVE(R.string.borrower_status_active),
    SETTLED(R.string.borrower_status_settled),
    NO_LOANS(R.string.borrower_status_no_loans),
}

fun BorrowerSummary.status(): BorrowerStatus = when {
    borrower.isArchived -> BorrowerStatus.ARCHIVED
    hasOverdue -> BorrowerStatus.OVERDUE
    openLoanCount > 0 -> BorrowerStatus.ACTIVE
    settledLoanCount > 0 -> BorrowerStatus.SETTLED
    else -> BorrowerStatus.NO_LOANS
}

@Composable
fun BorrowerStatusChip(status: BorrowerStatus, modifier: Modifier = Modifier) {
    val ext = DarazaTheme.colors
    val (container, content) = when (status) {
        BorrowerStatus.OVERDUE -> ext.roseTile to ext.onRoseTile
        BorrowerStatus.ACTIVE -> ext.mintTile to ext.onMintTile
        BorrowerStatus.SETTLED -> ext.tealTile to ext.onTealTile
        BorrowerStatus.ARCHIVED, BorrowerStatus.NO_LOANS -> ext.neutralTile to ext.onNeutralTile
    }
    StatusBadgePill(
        text = stringResource(status.labelRes),
        containerColor = container,
        contentColor = content,
        modifier = modifier,
    )
}
