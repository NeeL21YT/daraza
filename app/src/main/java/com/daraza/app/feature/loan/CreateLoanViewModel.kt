package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.finance.EstimatePoint
import com.daraza.app.domain.finance.LoanEstimator
import com.daraza.app.domain.finance.LoanMaturityCalculator
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.validation.BorrowerValidator
import com.daraza.app.domain.validation.InterestConfigurationValidator
import com.daraza.app.domain.validation.LoanValidator
import com.daraza.app.ui.components.FieldMessage
import com.daraza.app.util.AmountInput
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LoanStep { BORROWER, AMOUNT, TYPE, INTEREST, REPAYMENT, REVIEW;
    val number: Int get() = ordinal + 1

    companion object { val total = entries.size }
}

data class AddBorrowerDialogState(
    val name: String = "",
    val phone: String = "",
    val nameError: FieldMessage? = null,
    val phoneError: FieldMessage? = null,
    val isSaving: Boolean = false,
    val error: String? = null,
)

/** Everything the wizard shows. Immutable: each change produces a new state. */
data class CreateLoanUiState(
    val step: LoanStep = LoanStep.BORROWER,
    val today: LocalDate,
    // 1. borrower
    val borrowerQuery: String = "",
    val borrowers: List<Borrower> = emptyList(),
    val selectedBorrower: Borrower? = null,
    val borrowerError: FieldMessage? = null,
    val addBorrower: AddBorrowerDialogState? = null,
    // 2. amount
    val amountText: String = "",
    val amountError: FieldMessage? = null,
    val lendingDate: LocalDate = today,
    val dateError: FieldMessage? = null,
    // 3. type
    val loanType: LoanType = LoanType.OPEN_ENDED,
    val maturityDate: LocalDate? = null,
    val maturityError: FieldMessage? = null,
    // 4. interest
    val calculationType: InterestCalculationType = InterestCalculationType.SIMPLE,
    val rateText: String = "",
    val rateError: FieldMessage? = null,
    val ratePeriod: InterestRatePeriod = InterestRatePeriod.MONTHLY,
    val customDaysText: String = "",
    val customDaysError: FieldMessage? = null,
    val compounding: CompoundingFrequency = CompoundingFrequency.MONTHLY,
    val dayCount: DayCountConvention = InterestConfiguration.defaultDayCountFor(InterestRatePeriod.MONTHLY),
    /** False until the user picks a convention themselves; until then it follows the recommended default for the rate period. */
    val dayCountChosen: Boolean = false,
    val overdueEnabled: Boolean = false,
    val overdueRateText: String = "",
    val overdueRateError: FieldMessage? = null,
    // 5. repayments
    val allocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
    // 6. review
    val notes: String = "",
    val estimate: List<EstimatePoint> = emptyList(),
    val estimateError: String? = null,
    val showConfirm: Boolean = false,
    val isSubmitting: Boolean = false,
    val submitError: String? = null,
    /** Set once the loan exists; the screen navigates to it. */
    val createdLoanId: String? = null,
) {
    val visibleBorrowers: List<Borrower> get() = borrowers.filter { PortfolioCalculator.matchesSearch(it, borrowerQuery) }
    val principal: Money? get() = AmountInput.parse(amountText)
}

sealed interface CreateLoanEvent {
    data object Next : CreateLoanEvent
    data object Previous : CreateLoanEvent

    data class BorrowerQueryChanged(val text: String) : CreateLoanEvent
    data class BorrowerSelected(val borrower: Borrower) : CreateLoanEvent
    data object AddBorrowerClicked : CreateLoanEvent
    data class NewBorrowerNameChanged(val text: String) : CreateLoanEvent
    data class NewBorrowerPhoneChanged(val text: String) : CreateLoanEvent
    data object NewBorrowerSave : CreateLoanEvent
    data object NewBorrowerDismiss : CreateLoanEvent

    data class AmountChanged(val text: String) : CreateLoanEvent
    data class LendingDateChanged(val date: LocalDate) : CreateLoanEvent
    data class LoanTypeChanged(val type: LoanType) : CreateLoanEvent
    data class MaturityChanged(val date: LocalDate) : CreateLoanEvent
    data class MaturityAfterMonths(val months: Long) : CreateLoanEvent

    data class CalculationTypeChanged(val type: InterestCalculationType) : CreateLoanEvent
    data class RateChanged(val text: String) : CreateLoanEvent
    data class RatePeriodChanged(val period: InterestRatePeriod) : CreateLoanEvent
    data class CustomDaysChanged(val text: String) : CreateLoanEvent
    data class CompoundingChanged(val frequency: CompoundingFrequency) : CreateLoanEvent
    data class DayCountChanged(val convention: DayCountConvention) : CreateLoanEvent
    data class OverdueEnabledChanged(val enabled: Boolean) : CreateLoanEvent
    data class OverdueRateChanged(val text: String) : CreateLoanEvent

    data class AllocationChanged(val allocation: RepaymentAllocation) : CreateLoanEvent
    data class NotesChanged(val text: String) : CreateLoanEvent

    data object CreateClicked : CreateLoanEvent
    data object ConfirmCreate : CreateLoanEvent
    data object DismissConfirm : CreateLoanEvent
    data object CreatedHandled : CreateLoanEvent
}

/**
 * The guided loan creation workflow. It validates input and builds the request; it does NOT calculate interest
 * (the estimate comes from `LoanEstimator`, the real engine) and it does not talk to the database except through repositories.
 * `requestId` is generated once, so tapping "Create" twice can never create two loans.
 */
class CreateLoanViewModel(
    private val borrowers: BorrowerRepository,
    private val loans: LoanRepository,
    private val clock: Clock,
    private val initialBorrowerId: String?,
    private val requestId: String = UUID.randomUUID().toString(),
) : ViewModel() {

    private val _state = MutableStateFlow(
        CreateLoanUiState(
            today = LocalDate.now(clock),
            step = if (initialBorrowerId != null) LoanStep.AMOUNT else LoanStep.BORROWER,
        ),
    )
    val uiState: StateFlow<CreateLoanUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            borrowers.observeBorrowers(includeArchived = false)
                .catch { /* the list stays empty; the user can still add a borrower */ }
                .collect { list -> _state.update { it.copy(borrowers = list) } }
        }
        if (initialBorrowerId != null) {
            viewModelScope.launch {
                (borrowers.getBorrower(initialBorrowerId) as? DomainResult.Success)?.value?.let { b ->
                    _state.update { it.copy(selectedBorrower = b) }
                }
            }
        }
    }

    /** Returns true if the wizard handled "back" by moving to the previous step; false means leave the wizard. */
    fun onBackPressed(): Boolean {
        val s = _state.value
        if (s.isSubmitting) return true
        if (s.step == LoanStep.BORROWER) return false
        _state.update { it.copy(step = LoanStep.entries[it.step.ordinal - 1], showConfirm = false) }
        return true
    }

    fun onEvent(e: CreateLoanEvent) {
        when (e) {
            CreateLoanEvent.Next -> next()
            CreateLoanEvent.Previous -> onBackPressed()

            is CreateLoanEvent.BorrowerQueryChanged -> _state.update { it.copy(borrowerQuery = e.text) }
            is CreateLoanEvent.BorrowerSelected -> _state.update { it.copy(selectedBorrower = e.borrower, borrowerError = null) }
            CreateLoanEvent.AddBorrowerClicked -> _state.update { it.copy(addBorrower = AddBorrowerDialogState()) }
            is CreateLoanEvent.NewBorrowerNameChanged -> _state.update { it.copy(addBorrower = it.addBorrower?.copy(name = e.text, nameError = null, error = null)) }
            is CreateLoanEvent.NewBorrowerPhoneChanged -> _state.update { it.copy(addBorrower = it.addBorrower?.copy(phone = e.text, phoneError = null, error = null)) }
            CreateLoanEvent.NewBorrowerDismiss -> _state.update { it.copy(addBorrower = null) }
            CreateLoanEvent.NewBorrowerSave -> saveNewBorrower()

            is CreateLoanEvent.AmountChanged -> _state.update { it.copy(amountText = AmountInput.sanitize(e.text), amountError = null) }
            is CreateLoanEvent.LendingDateChanged -> _state.update { it.copy(lendingDate = e.date, dateError = null, maturityError = null) }
            is CreateLoanEvent.LoanTypeChanged -> _state.update { it.copy(loanType = e.type, maturityError = null) }
            is CreateLoanEvent.MaturityChanged -> _state.update { it.copy(maturityDate = e.date, maturityError = null) }
            is CreateLoanEvent.MaturityAfterMonths -> _state.update {
                it.copy(maturityDate = LoanMaturityCalculator.maturityAfterMonths(it.lendingDate, e.months), maturityError = null)
            }

            is CreateLoanEvent.CalculationTypeChanged -> _state.update { it.copy(calculationType = e.type) }
            is CreateLoanEvent.RateChanged -> _state.update { it.copy(rateText = AmountInput.sanitizeDecimal(e.text, 6, 4), rateError = null) }
            is CreateLoanEvent.RatePeriodChanged -> _state.update {
                it.copy(
                    ratePeriod = e.period, customDaysError = null, rateError = null,
                    dayCount = if (it.dayCountChosen) it.dayCount else InterestConfiguration.defaultDayCountFor(e.period),
                )
            }
            is CreateLoanEvent.CustomDaysChanged -> _state.update { it.copy(customDaysText = e.text.filter(Char::isDigit).take(4), customDaysError = null) }
            is CreateLoanEvent.CompoundingChanged -> _state.update { it.copy(compounding = e.frequency) }
            is CreateLoanEvent.DayCountChanged -> _state.update { it.copy(dayCount = e.convention, dayCountChosen = true) }
            is CreateLoanEvent.OverdueEnabledChanged -> _state.update { it.copy(overdueEnabled = e.enabled, overdueRateError = null) }
            is CreateLoanEvent.OverdueRateChanged -> _state.update { it.copy(overdueRateText = AmountInput.sanitizeDecimal(e.text, 6, 4), overdueRateError = null) }

            is CreateLoanEvent.AllocationChanged -> _state.update { it.copy(allocation = e.allocation) }
            is CreateLoanEvent.NotesChanged -> _state.update { it.copy(notes = e.text) }

            CreateLoanEvent.CreateClicked -> _state.update { it.copy(showConfirm = true, submitError = null) }
            CreateLoanEvent.DismissConfirm -> _state.update { if (it.isSubmitting) it else it.copy(showConfirm = false) }
            CreateLoanEvent.ConfirmCreate -> submit()
            CreateLoanEvent.CreatedHandled -> _state.update { it.copy(createdLoanId = null) }
        }
    }

    // ------------------------------------------------------------------ step validation

    private fun next() {
        val s = _state.value
        val ok = when (s.step) {
            LoanStep.BORROWER -> validateBorrower()
            LoanStep.AMOUNT -> validateAmount()
            LoanStep.TYPE -> validateType()
            LoanStep.INTEREST -> validateInterest()
            LoanStep.REPAYMENT -> true
            LoanStep.REVIEW -> false
        }
        if (!ok) return
        val nextStep = LoanStep.entries[s.step.ordinal + 1]
        _state.update { it.copy(step = nextStep) }
        if (nextStep == LoanStep.REVIEW) computeEstimate()
    }

    private fun validateBorrower(): Boolean {
        if (_state.value.selectedBorrower != null) return true
        _state.update { it.copy(borrowerError = FieldMessage.Res(R.string.error_choose_borrower)) }
        return false
    }

    private fun validateAmount(): Boolean {
        val s = _state.value
        val principal = s.principal
        val amountError: FieldMessage? = when {
            s.amountText.isBlank() || principal == null -> FieldMessage.Res(R.string.error_amount_required)
            principal.amountInPaise <= 0 -> FieldMessage.Res(R.string.error_amount_positive)
            principal.amountInPaise > LoanValidator.MAX_PRINCIPAL_PAISE -> FieldMessage.Res(R.string.error_amount_too_large)
            else -> null
        }
        val dateError = if (s.lendingDate.isAfter(s.today)) FieldMessage.Res(R.string.error_lending_date_future) else null
        _state.update { it.copy(amountError = amountError, dateError = dateError) }
        return amountError == null && dateError == null
    }

    private fun validateType(): Boolean {
        val s = _state.value
        if (s.loanType == LoanType.OPEN_ENDED) return true
        val m = s.maturityDate
        val error = when {
            m == null -> FieldMessage.Res(R.string.error_maturity_required)
            !m.isAfter(s.lendingDate) -> FieldMessage.Res(R.string.error_maturity_after_lending)
            else -> null
        }
        _state.update { it.copy(maturityError = error) }
        return error == null
    }

    private fun validateInterest(): Boolean {
        val s = _state.value
        var rateError: FieldMessage? = null
        var customError: FieldMessage? = null
        var overdueError: FieldMessage? = null

        val rate = s.rateText.trim().trimEnd('.').takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
        if (rate == null) rateError = FieldMessage.Res(R.string.error_rate_required)
        val customDays = s.customDaysText.toIntOrNull()
        if (s.ratePeriod == InterestRatePeriod.CUSTOM && (customDays == null || customDays !in 1..InterestConfigurationValidator.MAX_CUSTOM_PERIOD_DAYS)) {
            customError = FieldMessage.Res(R.string.error_custom_days)
        }
        val overdueOn = s.overdueEnabled && s.loanType == LoanType.FIXED_TERM
        if (overdueOn && s.overdueRateText.trim().trimEnd('.').let { it.isEmpty() || runCatching { BigDecimal(it) }.isFailure }) {
            overdueError = FieldMessage.Res(R.string.error_overdue_rate_required)
        }
        if (rateError == null && customError == null && overdueError == null) {
            // The domain validator is the single source of truth for what a valid configuration is.
            val config = buildConfiguration(s)
            if (config == null) {
                rateError = FieldMessage.Res(R.string.error_rate_required)
            } else {
                val failure = InterestConfigurationValidator.validate(config)
                if (failure is DomainResult.Failure) {
                    val err = failure.error
                    // Show the domain's own explanation under the field that caused it.
                    val msg = FieldMessage.Text(err.message)
                    if (overdueOn && err.message.contains("overdue", ignoreCase = true)) overdueError = msg else rateError = msg
                }
            }
        }
        _state.update { it.copy(rateError = rateError, customDaysError = customError, overdueRateError = overdueError) }
        return rateError == null && customError == null && overdueError == null
    }

    private fun buildConfiguration(s: CreateLoanUiState): InterestConfiguration? {
        val rate = s.rateText.trim().trimEnd('.').takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: return null
        val compound = s.calculationType == InterestCalculationType.COMPOUND
        val overdueOn = s.overdueEnabled && s.loanType == LoanType.FIXED_TERM
        return InterestConfiguration(
            id = DRAFT_CONFIGURATION_ID,
            calculationType = s.calculationType,
            rate = rate,
            ratePeriod = s.ratePeriod,
            customPeriodDays = if (s.ratePeriod == InterestRatePeriod.CUSTOM) s.customDaysText.toIntOrNull() else null,
            dayCountConvention = s.dayCount,
            compoundingFrequency = if (compound) s.compounding else CompoundingFrequency.NONE,
            repaymentAllocation = s.allocation,
            overdueRateEnabled = overdueOn,
            overdueRate = if (overdueOn) runCatching { BigDecimal(s.overdueRateText.trim().trimEnd('.')) }.getOrNull() else null,
            effectiveDate = s.lendingDate,
            createdAt = clock.instant(),
        )
    }

    private fun computeEstimate() {
        val s = _state.value
        val config = buildConfiguration(s)
        val principal = s.principal
        if (config == null || principal == null) {
            _state.update { it.copy(estimate = emptyList(), estimateError = null) }
            return
        }
        when (val r = LoanEstimator.estimate(principal, s.lendingDate, s.loanType, if (s.loanType == LoanType.FIXED_TERM) s.maturityDate else null, config)) {
            is DomainResult.Success -> _state.update { it.copy(estimate = r.value, estimateError = null) }
            is DomainResult.Failure -> _state.update { it.copy(estimate = emptyList(), estimateError = r.error.message) }
        }
    }

    // ------------------------------------------------------------------ add borrower inline

    private fun saveNewBorrower() {
        val dialog = _state.value.addBorrower ?: return
        if (dialog.isSaving) return
        val input = NewBorrower(name = dialog.name, phoneNumber = dialog.phone)
        val v = BorrowerValidator.validate(input)
        if (v is DomainResult.Failure) {
            val err = v.error as? DomainError.InvalidBorrower
            _state.update {
                it.copy(
                    addBorrower = dialog.copy(
                        nameError = if (err?.field == BorrowerValidator.FIELD_NAME) FieldMessage.Res(if (dialog.name.isBlank()) R.string.error_name_required else R.string.error_name_too_long) else null,
                        phoneError = if (err?.field == BorrowerValidator.FIELD_PHONE) FieldMessage.Res(R.string.error_phone_invalid) else null,
                    ),
                )
            }
            return
        }
        _state.update { it.copy(addBorrower = dialog.copy(isSaving = true, error = null)) }
        viewModelScope.launch {
            when (val r = borrowers.createBorrower(input)) {
                // The new borrower is selected immediately; everything already typed in the wizard is kept.
                is DomainResult.Success -> _state.update { it.copy(selectedBorrower = r.value, borrowerError = null, addBorrower = null) }
                is DomainResult.Failure -> _state.update { it.copy(addBorrower = it.addBorrower?.copy(isSaving = false, error = r.error.message)) }
            }
        }
    }

    // ------------------------------------------------------------------ submit

    private fun submit() {
        val s = _state.value
        if (s.isSubmitting) return // repeated taps while saving are ignored
        val borrower = s.selectedBorrower ?: return
        val principal = s.principal ?: return
        val config = buildConfiguration(s) ?: return
        _state.update { it.copy(isSubmitting = true, submitError = null) }
        viewModelScope.launch {
            val request = NewLoanRequest(
                requestId = requestId,
                borrowerId = borrower.id,
                principal = principal,
                lendingDate = s.lendingDate,
                loanType = s.loanType,
                maturityDate = if (s.loanType == LoanType.FIXED_TERM) s.maturityDate else null,
                configuration = config,
                notes = s.notes,
            )
            when (val r = loans.createLoanWithConfiguration(request)) {
                is DomainResult.Success -> _state.update { it.copy(isSubmitting = false, showConfirm = false, createdLoanId = r.value.id) }
                is DomainResult.Failure -> _state.update { it.copy(isSubmitting = false, submitError = r.error.message) }
            }
        }
    }

    companion object {
        /** The domain validator requires an id; the repository replaces this with a real one when the loan is saved. */
        const val DRAFT_CONFIGURATION_ID = "draft"

        fun factory(borrowers: BorrowerRepository, loans: LoanRepository, clock: Clock, initialBorrowerId: String?) = viewModelFactory {
            initializer { CreateLoanViewModel(borrowers, loans, clock, initialBorrowerId) }
        }
    }
}
