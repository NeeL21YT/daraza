package com.daraza.app.feature.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.daraza.app.R
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.StatusChip
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter

/** One loan in a list (borrower profile, loan picker). Shared by features, so it lives in `feature/common`. */
@Composable
fun LoanRow(summary: LoanSummary, onClick: () -> Unit) {
    DarazaCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(stringResource(R.string.loan_row_title, DateFormatter.format(summary.loan.lendingDate)), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(summary.status)
                    Text(stringResource(summary.loan.loanType.labelRes()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    stringResource(R.string.loan_row_lent, CurrencyFormatter.formatInr(summary.loan.principal.amountInPaise)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(stringResource(R.string.label_outstanding), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AmountText(summary.outstanding, style = AmountTextStyle.Compact)
            }
        }
    }
}
