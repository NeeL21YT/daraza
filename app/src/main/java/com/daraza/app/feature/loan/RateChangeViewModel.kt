package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.validation.InterestConfigurationValidator
import com.daraza.app.ui.components.FieldMessage
import com.daraza.app.util.AmountInput
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RateChangeUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val blocked: Boolean = false,
    val borrowerName: String = "",
    val current: InterestConfiguration? = null,
    val isFixedTerm: Boolean = false,
    val rateText: String = "",
    val rateError: FieldMessage? = null,
    val ratePeriod: InterestRatePeriod = InterestRatePeriod.MONTHLY,
    val customDaysText: String = "",
    val customDaysError: FieldMessage? = null,
    val overdueEnabled: Boolean = false,
    val overdueRateText: String = "",
    val overdueError: FieldMessage? = null,
    val allocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
    val effectiveDate: LocalDate? = null,
    /** The new rate cannot start before this date (the day after the current rate began, and not before the latest entry). */
    val minDate: LocalDate? = null,
    val dateError: FieldMessage? = null,
    val showConfirm: Boolean = false,
    val isSaving: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
)

sealed interface RateChangeEvent {
    data class RateChanged(val text: String) : RateChangeEvent
    data class PeriodChanged(val period: InterestRatePeriod) : RateChangeEvent
    data class CustomDaysChanged(val text: String) : RateChangeEvent
    data class OverdueEnabledChanged(val enabled: Boolean) : RateChangeEvent
    data class OverdueRateChanged(val text: String) : RateChangeEvent
    data class AllocationChanged(val allocation: RepaymentAllocation) : RateChangeEvent
    data class DateChanged(val date: LocalDate) : RateChangeEvent
    data object SaveClicked : RateChangeEvent
    data object ConfirmSave : RateChangeEvent
    data object DismissConfirm : RateChangeEvent
    data object SavedHandled : RateChangeEvent
}

/**
 * Changes a loan's interest rate FROM a date. The previous configuration stays in force for every earlier day, so interest already
 * accrued, and repayment splits already recorded, never change. (Calculation type, compounding and day counting stay as they were.)
 */
class RateChangeViewModel(
    private val loanId: String,
    private val portfolio: PortfolioRepository,
    private val loans: LoanRepository,
    private val clock: Clock,
) : ViewModel() {
    private val _state = MutableStateFlow(RateChangeUiState())
    val uiState: StateFlow<RateChangeUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val today = LocalDate.now(clock)
            val d = portfolio.observeLoanDetail(loanId, flowOf(today)).first()
            if (d == null) { _state.update { it.copy(isLoading = false, notFound = true) }; return@launch }
            val cfg = d.currentConfiguration
            val min = listOfNotNull(cfg.effectiveDate.plusDays(1), d.latestEntryDate).max()
            _state.update {
                it.copy(
                    isLoading = false, blocked = d.status !in setOf(LoanStatus.ACTIVE, LoanStatus.MATURED, LoanStatus.OVERDUE),
                    borrowerName = d.borrower.name, current = cfg, isFixedTerm = d.loan.loanType == LoanType.FIXED_TERM,
                    rateText = cfg.rate.stripTrailingZeros().toPlainString(), ratePeriod = cfg.ratePeriod,
                    customDaysText = cfg.customPeriodDays?.toString().orEmpty(),
                    overdueEnabled = cfg.overdueRateEnabled, overdueRateText = cfg.overdueRate?.stripTrailingZeros()?.toPlainString().orEmpty(),
                    allocation = cfg.repaymentAllocation, minDate = min, effectiveDate = maxOf(today, min),
                )
            }
        }
    }

    fun onEvent(e: RateChangeEvent) {
        when (e) {
            is RateChangeEvent.RateChanged -> _state.update { it.copy(rateText = AmountInput.sanitizeDecimal(e.text, 6, 4), rateError = null, error = null) }
            is RateChangeEvent.PeriodChanged -> _state.update { it.copy(ratePeriod = e.period, customDaysError = null, rateError = null) }
            is RateChangeEvent.CustomDaysChanged -> _state.update { it.copy(customDaysText = e.text.filter(Char::isDigit).take(4), customDaysError = null) }
            is RateChangeEvent.OverdueEnabledChanged -> _state.update { it.copy(overdueEnabled = e.enabled, overdueError = null) }
            is RateChangeEvent.OverdueRateChanged -> _state.update { it.copy(overdueRateText = AmountInput.sanitizeDecimal(e.text, 6, 4), overdueError = null) }
            is RateChangeEvent.AllocationChanged -> _state.update { it.copy(allocation = e.allocation) }
            is RateChangeEvent.DateChanged -> _state.update { it.copy(effectiveDate = e.date, dateError = null, error = null) }
            RateChangeEvent.SaveClicked -> validate()
            RateChangeEvent.ConfirmSave -> save()
            RateChangeEvent.DismissConfirm -> _state.update { if (it.isSaving) it else it.copy(showConfirm = false) }
            RateChangeEvent.SavedHandled -> _state.update { it.copy(saved = false) }
        }
    }

    private fun buildConfiguration(s: RateChangeUiState): InterestConfiguration? {
        val cur = s.current ?: return null
        val rate = s.rateText.trim().trimEnd('.').takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: return null
        val overdueOn = s.overdueEnabled && s.isFixedTerm
        return cur.copy(
            id = CreateLoanViewModel.DRAFT_CONFIGURATION_ID, rate = rate, ratePeriod = s.ratePeriod,
            customPeriodDays = if (s.ratePeriod == InterestRatePeriod.CUSTOM) s.customDaysText.toIntOrNull() else null,
            overdueRateEnabled = overdueOn,
            overdueRate = if (overdueOn) runCatching { BigDecimal(s.overdueRateText.trim().trimEnd('.')) }.getOrNull() else null,
            repaymentAllocation = s.allocation, effectiveDate = s.effectiveDate ?: cur.effectiveDate, createdAt = clock.instant(),
        )
    }

    private fun validate() {
        val s = _state.value
        val cur = s.current ?: return
        if (s.isSaving) return
        var rateError: FieldMessage? = null
        var customError: FieldMessage? = null
        var overdueError: FieldMessage? = null
        var dateError: FieldMessage? = null
        if (s.rateText.trim().trimEnd('.').isEmpty()) rateError = FieldMessage.Res(R.string.error_rate_required)
        if (s.ratePeriod == InterestRatePeriod.CUSTOM && (s.customDaysText.toIntOrNull() ?: 0) !in 1..InterestConfigurationValidator.MAX_CUSTOM_PERIOD_DAYS) {
            customError = FieldMessage.Res(R.string.error_custom_days)
        }
        if (s.overdueEnabled && s.isFixedTerm && s.overdueRateText.trim().trimEnd('.').isEmpty()) overdueError = FieldMessage.Res(R.string.error_overdue_rate_required)
        val date = s.effectiveDate
        if (date == null || (s.minDate != null && date.isBefore(s.minDate))) dateError = FieldMessage.Res(R.string.error_rate_date_too_early)
        if (rateError == null && customError == null && overdueError == null && dateError == null) {
            val config = buildConfiguration(s)
            if (config == null) rateError = FieldMessage.Res(R.string.error_rate_required)
            else (InterestConfigurationValidator.validateRateChange(cur, config) as? DomainResult.Failure)?.let { rateError = FieldMessage.Text(it.error.message) }
        }
        _state.update { it.copy(rateError = rateError, customDaysError = customError, overdueError = overdueError, dateError = dateError) }
        if (rateError == null && customError == null && overdueError == null && dateError == null) _state.update { it.copy(showConfirm = true) }
    }

    private fun save() {
        val s = _state.value
        if (s.isSaving) return
        val config = buildConfiguration(s) ?: return
        _state.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            when (val r = loans.changeInterestConfiguration(loanId, config)) {
                is DomainResult.Success -> _state.update { it.copy(isSaving = false, showConfirm = false, saved = true) }
                is DomainResult.Failure -> _state.update { it.copy(isSaving = false, showConfirm = false, error = r.error.message) }
            }
        }
    }

    companion object {
        fun factory(loanId: String, portfolio: PortfolioRepository, loans: LoanRepository, clock: Clock) = viewModelFactory {
            initializer { RateChangeViewModel(loanId, portfolio, loans, clock) }
        }
    }
}
