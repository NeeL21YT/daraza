package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.feature.common.LoanRow
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

@Composable
fun LoanPickerRoute(onBack: () -> Unit, onPick: (String) -> Unit, onCreateLoan: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: LoanPickerViewModel = viewModel(factory = LoanPickerViewModel.factory(container.portfolioRepository, container.todayTicker.today))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.pick_loan_title), onBack = onBack)
        when {
            state.isLoading -> LoadingView()
            state.loans.isEmpty() -> MessageView(
                stringResource(R.string.pick_loan_empty_title), stringResource(R.string.pick_loan_empty_body),
                action = { Button(onClick = onCreateLoan, shape = androidx.compose.foundation.shape.RoundedCornerShape(50)) { Text(stringResource(R.string.action_create_loan)) } },
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(items = state.loans, key = { it.loan.id }) { s ->
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                        Text(s.borrowerName, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = Spacing.xxs))
                        LoanRow(s) { onPick(s.loan.id) }
                    }
                }
            }
        }
    }
}
