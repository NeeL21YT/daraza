package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.repository.PortfolioRepository
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class LoanDetailsUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val detail: LoanDetailView? = null,
)

/** Live loan details. Every balance in [LoanDetailView] comes from `LoanBalanceCalculator`; this class only exposes it. */
class LoanDetailsViewModel(portfolio: PortfolioRepository, loanId: String, today: Flow<LocalDate>) : ViewModel() {
    val uiState: StateFlow<LoanDetailsUiState> = portfolio.observeLoanDetail(loanId, today)
        .map { LoanDetailsUiState(isLoading = false, notFound = it == null, detail = it) }
        .catch { emit(LoanDetailsUiState(isLoading = false, notFound = true)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoanDetailsUiState())

    companion object {
        fun factory(portfolio: PortfolioRepository, loanId: String, today: Flow<LocalDate>) = viewModelFactory {
            initializer { LoanDetailsViewModel(portfolio, loanId, today) }
        }
    }
}
