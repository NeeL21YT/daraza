package com.daraza.app.feature.borrower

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.theme.DarazaTheme

@Composable
fun BorrowerFormRoute(borrowerId: String?, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: BorrowerFormViewModel = viewModel(factory = BorrowerFormViewModel.factory(container.borrowerRepository, borrowerId))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val savedMessage = stringResource(if (borrowerId == null) R.string.borrower_created else R.string.borrower_updated)
    LaunchedEffect(state.savedBorrowerId) {
        state.savedBorrowerId?.let { id ->
            snackbar(savedMessage)
            viewModel.onSavedHandled()
            onSaved(id)
        }
    }
    BorrowerFormScreen(state, viewModel::onEvent, onBack)
}

@Composable
fun BorrowerFormScreen(state: BorrowerFormUiState, onEvent: (BorrowerFormEvent) -> Unit, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        ScreenTopBar(
            title = stringResource(if (state.isEdit) R.string.borrower_edit_title else R.string.borrower_add_title),
            onBack = onBack,
        )
        when {
            state.isLoading -> LoadingView()
            state.loadFailed -> MessageView(stringResource(R.string.borrower_not_found_title), stringResource(R.string.borrower_not_found_body))
            else -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    HintCard(stringResource(R.string.borrower_form_hint))
                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            DarazaTextField(
                                value = state.name, onValueChange = { onEvent(BorrowerFormEvent.NameChanged(it)) },
                                label = stringResource(R.string.field_full_name),
                                error = state.nameError?.let { stringResource(it) },
                            )
                            DarazaTextField(
                                value = state.phone, onValueChange = { onEvent(BorrowerFormEvent.PhoneChanged(it)) },
                                label = stringResource(R.string.field_phone), keyboardType = KeyboardType.Phone,
                                supportingText = stringResource(R.string.field_optional),
                                error = state.phoneError?.let { stringResource(it) },
                            )
                            DarazaTextField(
                                value = state.email, onValueChange = { onEvent(BorrowerFormEvent.EmailChanged(it)) },
                                label = stringResource(R.string.field_email), keyboardType = KeyboardType.Email,
                                supportingText = stringResource(R.string.field_optional),
                                error = state.emailError?.let { stringResource(it) },
                            )
                            DarazaTextField(
                                value = state.address, onValueChange = { onEvent(BorrowerFormEvent.AddressChanged(it)) },
                                label = stringResource(R.string.field_address), supportingText = stringResource(R.string.field_optional),
                                singleLine = false, minLines = 2,
                            )
                            DarazaTextField(
                                value = state.notes, onValueChange = { onEvent(BorrowerFormEvent.NotesChanged(it)) },
                                label = stringResource(R.string.field_notes), supportingText = stringResource(R.string.field_optional),
                                singleLine = false, minLines = 2,
                            )
                        }
                    }
                    state.saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                Button(
                    onClick = { onEvent(BorrowerFormEvent.Save) },
                    enabled = !state.isSaving,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.screenHorizontal)
                        .heightIn(min = Size.fab),
                ) { Text(stringResource(R.string.action_save), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}
