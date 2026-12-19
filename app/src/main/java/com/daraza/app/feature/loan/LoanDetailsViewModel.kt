package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.isOpen
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.ui.components.FieldMessage
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoanDetailsUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val detail: LoanDetailView? = null,
    val repayments: List<Repayment> = emptyList(),
    val projections: List<LoanBalance> = emptyList(),
    /** True only when the engine would allow cancelling: an unsettled loan with no repayments recorded. */
    val canCancel: Boolean = false,
)

/**
 * The "Cancel loan" confirmation. The reason text is deliberately NOT here: it lives in the dialog itself, so typing never
 * waits on this ViewModel (which reloads balances) and no keystroke can be dropped or move the cursor.
 */
data class CancelLoanState(
    val visible: Boolean = false,
    val isWorking: Boolean = false,
    val error: FieldMessage? = null,
)

sealed interface CancelLoanEvent {
    data object Open : CancelLoanEvent
    data object Dismiss : CancelLoanEvent
    /** [reason] is the text the user typed; a blank reason is refused. */
    data class Confirm(val reason: String) : CancelLoanEvent
}

/** Live loan details. Every balance and projection comes from `LoanBalanceCalculator` via repositories. */
class LoanDetailsViewModel(
    portfolio: PortfolioRepository,
    private val loanId: String,
    today: Flow<LocalDate>,
    private val loans: LoanRepository? = null,
    repayments: RepaymentRepository? = null,
) : ViewModel() {
    private val repaymentFlow: Flow<List<Repayment>> =
        repayments?.observeRepayments(loanId) ?: flowOf(emptyList())

    private val cancelState = MutableStateFlow(CancelLoanState())

    /** Separate from [uiState] so the dialog never depends on the heavier balance stream. */
    val cancel: StateFlow<CancelLoanState> = cancelState

    fun onCancelEvent(event: CancelLoanEvent) {
        when (event) {
            CancelLoanEvent.Open -> cancelState.value = CancelLoanState(visible = true)
            CancelLoanEvent.Dismiss -> cancelState.update { if (it.isWorking) it else CancelLoanState() }
            is CancelLoanEvent.Confirm -> confirmCancel(event.reason)
        }
    }

    private fun confirmCancel(reason: String) {
        val current = cancelState.value
        val repo = loans ?: return
        if (current.isWorking || reason.isBlank()) return
        cancelState.update { it.copy(isWorking = true, error = null) }
        viewModelScope.launch {
            when (val result = repo.cancelLoan(loanId, reason.trim())) {
                is DomainResult.Success<*> -> cancelState.value = CancelLoanState()
                is DomainResult.Failure -> cancelState.update {
                    it.copy(
                        isWorking = false,
                        error = if (result.error is DomainError.LoanHasFinancialHistory) FieldMessage.Res(R.string.cancel_loan_has_history) else FieldMessage.Text(result.error.message),
                    )
                }
            }
        }
    }

    val uiState: StateFlow<LoanDetailsUiState> =
        combine(portfolio.observeLoanDetail(loanId, today), repaymentFlow, today) { detail, reps, currentDay ->
            val projected = if (detail != null && loans != null && detail.status.isOpen) {
                val targetDates = buildList {
                    detail.loan.maturityDate?.takeIf { it.isAfter(currentDay) }?.let { add(it) }
                    add(currentDay.plusMonths(1))
                    add(currentDay.plusMonths(3))
                    add(currentDay.plusYears(1))
                }.distinct().sorted()
                targetDates.mapNotNull { target -> loans.getLoanBalance(loanId, target).getOrNull() }
            } else {
                emptyList()
            }
            LoanDetailsUiState(
                isLoading = false,
                notFound = detail == null,
                detail = detail,
                repayments = reps,
                projections = projected,
                canCancel = loans != null && detail != null && reps.isEmpty() &&
                    (detail.status.isOpen || detail.status == LoanStatus.DRAFT),
            )
        }
            .catch { emit(LoanDetailsUiState(isLoading = false, notFound = true)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoanDetailsUiState())

    companion object {
        fun factory(
            portfolio: PortfolioRepository,
            loanId: String,
            today: Flow<LocalDate>,
            loans: LoanRepository? = null,
            repayments: RepaymentRepository? = null,
        ) = viewModelFactory {
            initializer { LoanDetailsViewModel(portfolio, loanId, today, loans, repayments) }
        }
    }
}
