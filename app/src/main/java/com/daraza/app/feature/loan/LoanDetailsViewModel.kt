package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.isOpen
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

data class LoanDetailsUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val detail: LoanDetailView? = null,
    val repayments: List<Repayment> = emptyList(),
    val projections: List<LoanBalance> = emptyList(),
)

/** Live loan details. Every balance and projection comes from `LoanBalanceCalculator` via repositories. */
class LoanDetailsViewModel(
    portfolio: PortfolioRepository,
    loanId: String,
    today: Flow<LocalDate>,
    loans: LoanRepository? = null,
    repayments: RepaymentRepository? = null,
) : ViewModel() {
    private val repaymentFlow: Flow<List<Repayment>> =
        repayments?.observeRepayments(loanId) ?: flowOf(emptyList())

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
