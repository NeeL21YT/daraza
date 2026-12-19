package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.domain.repository.LoanRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class TransactionHistoryUiState(
    val isLoading: Boolean = true,
    val items: List<FinancialTransaction> = emptyList(),
    val showInterestEntries: Boolean = false,
    /** Number of interest bookkeeping lines currently hidden. */
    val hiddenCount: Int = 0,
)

/** The loan's audit trail, newest first. Interest bookkeeping lines are hidden by default so real events stand out. */
class TransactionHistoryViewModel(loans: LoanRepository, loanId: String) : ViewModel() {
    private val showInterest = MutableStateFlow(false)

    val uiState: StateFlow<TransactionHistoryUiState> =
        combine(loans.observeTransactions(loanId), showInterest) { all, show ->
            val interest = setOf(TransactionType.INTEREST_ACCRUED, TransactionType.INTEREST_CAPITALIZED)
            val visible = if (show) all else all.filter { it.type !in interest }
            TransactionHistoryUiState(
                isLoading = false,
                items = visible.sortedWith(compareByDescending<FinancialTransaction> { it.recordedAt }.thenByDescending { it.effectiveDate }),
                showInterestEntries = show,
                hiddenCount = all.size - visible.size,
            )
        }
            .catch { emit(TransactionHistoryUiState(isLoading = false)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TransactionHistoryUiState())

    fun setShowInterestEntries(show: Boolean) = showInterest.update { show }

    companion object {
        fun factory(loans: LoanRepository, loanId: String) = viewModelFactory { initializer { TransactionHistoryViewModel(loans, loanId) } }
    }
}
