package com.daraza.app.feature.borrower

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.daraza.app.R
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.BorrowerSummary
import androidx.compose.foundation.layout.padding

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
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (status) {
        BorrowerStatus.OVERDUE -> scheme.errorContainer to scheme.onErrorContainer
        BorrowerStatus.ACTIVE -> scheme.primaryContainer to scheme.onPrimaryContainer
        BorrowerStatus.SETTLED -> scheme.secondaryContainer to scheme.onSecondaryContainer
        BorrowerStatus.ARCHIVED, BorrowerStatus.NO_LOANS -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.small, modifier = modifier) {
        Text(
            text = stringResource(status.labelRes),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
        )
    }
}
