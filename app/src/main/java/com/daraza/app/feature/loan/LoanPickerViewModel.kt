package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.repository.PortfolioRepository
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class LoanPickerUiState(val isLoading: Boolean = true, val loans: List<LoanSummary> = emptyList())

/** "Record repayment" from the dashboard: choose which open loan the money is for. */
class LoanPickerViewModel(portfolio: PortfolioRepository, today: Flow<LocalDate>) : ViewModel() {
    val uiState: StateFlow<LoanPickerUiState> = portfolio.observePortfolio(today)
        .map { v ->
            LoanPickerUiState(
                isLoading = false,
                loans = v.loans.filter { it.isOpen }.sortedWith(compareBy({ it.borrowerName.lowercase() }, { it.loan.lendingDate })),
            )
        }
        .catch { emit(LoanPickerUiState(isLoading = false)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoanPickerUiState())

    companion object {
        fun factory(portfolio: PortfolioRepository, today: Flow<LocalDate>) = viewModelFactory { initializer { LoanPickerViewModel(portfolio, today) } }
    }
}
