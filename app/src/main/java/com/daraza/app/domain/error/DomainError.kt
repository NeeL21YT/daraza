package com.daraza.app.domain.error

import java.time.LocalDate

/**
 * Every way a financial operation can be rejected. Public domain APIs return these inside a
 * [DomainResult] so the UI can show a precise, translatable message and never sees raw
 * database or arithmetic exceptions.
 */
sealed class DomainError {
    abstract val message: String

    // ---- amounts
    data class InvalidLoanAmount(val amountInPaise: Long) : DomainError() {
        override val message get() = "Loan amount must be greater than zero (and within the supported limit)."
    }
    data class InvalidRepaymentAmount(val amountInPaise: Long) : DomainError() {
        override val message get() = "Repayment amount must be greater than zero."
    }
    data class RepaymentExceedsBalance(val amountInPaise: Long, val outstandingInPaise: Long) : DomainError() {
        override val message get() = "Repayment exceeds the amount outstanding on this loan."
    }
    data object FinancialOverflow : DomainError() {
        override val message get() = "The amount is too large to be handled safely."
    }
    data class InvalidCurrency(val currencyCode: String) : DomainError() {
        override val message get() = "Currency $currencyCode is not supported."
    }
    data class CurrencyMismatch(val expected: String, val actual: String) : DomainError() {
        override val message get() = "Currency mismatch: expected $expected but got $actual."
    }

    // ---- rates / configuration
    data class InvalidInterestRate(val reason: String) : DomainError() {
        override val message get() = "Invalid interest rate: $reason"
    }
    data class InvalidInterestConfiguration(val reason: String) : DomainError() {
        override val message get() = "Invalid interest configuration: $reason"
    }
    data class InterestConfigurationNotFound(val id: String) : DomainError() {
        override val message get() = "Interest configuration not found."
    }
    data class InterestConfigurationInUse(val id: String) : DomainError() {
        override val message get() = "This interest configuration is already used by a loan and cannot be edited. Create a new one and record a rate change instead."
    }

    // ---- dates
    data class InvalidMaturityDate(val reason: String) : DomainError() {
        override val message get() = "Invalid maturity date: $reason"
    }
    data class DateBeforeLendingDate(val date: LocalDate, val lendingDate: LocalDate) : DomainError() {
        override val message get() = "$date is before the lending date $lendingDate."
    }
    data class DateInFuture(val date: LocalDate, val today: LocalDate) : DomainError() {
        override val message get() = "$date is in the future (today is $today)."
    }
    data class OutOfOrderEntry(val date: LocalDate, val latestEventDate: LocalDate) : DomainError() {
        override val message get() =
            "An entry dated $date cannot be added after an entry dated $latestEventDate. Reverse the later entries first."
    }
    data class DateOutOfRange(val reason: String) : DomainError() {
        override val message get() = "Date out of supported range: $reason"
    }

    // ---- entities / state
    data class InvalidBorrower(val reason: String, val field: String? = null) : DomainError() {
        override val message get() = "Invalid borrower: $reason"
    }
    data class BorrowerNotFound(val id: String) : DomainError() {
        override val message get() = "Borrower not found."
    }
    data class BorrowerArchived(val id: String) : DomainError() {
        override val message get() = "This borrower is archived."
    }
    data class LoanNotFound(val id: String) : DomainError() {
        override val message get() = "Loan not found."
    }
    data class RepaymentNotFound(val id: String) : DomainError() {
        override val message get() = "Repayment not found."
    }
    data class LoanAlreadySettled(val loanId: String) : DomainError() {
        override val message get() = "This loan is already settled."
    }
    data class LoanNotActive(val loanId: String, val status: String) : DomainError() {
        override val message get() = "This loan is $status and cannot accept this operation."
    }
    data class LoanHasFinancialHistory(val loanId: String) : DomainError() {
        override val message get() = "This loan already has repayments or adjustments, so its financial terms can no longer be changed."
    }
    data class ConcurrentModification(val id: String) : DomainError() {
        override val message get() = "This record was changed by another operation. Reload and try again."
    }

    // ---- ledger / history
    data class DuplicateTransaction(val id: String) : DomainError() {
        override val message get() = "This transaction has already been recorded."
    }
    data class RepaymentAlreadyReversed(val id: String) : DomainError() {
        override val message get() = "This repayment has already been reversed."
    }
    data class ReversalNotAllowed(val reason: String) : DomainError() {
        override val message get() = "Reversal not allowed: $reason"
    }
    data class InvalidAdjustment(val reason: String) : DomainError() {
        override val message get() = "Invalid adjustment: $reason"
    }
    data class InconsistentHistory(val reason: String) : DomainError() {
        override val message get() = "The recorded history of this loan is inconsistent: $reason"
    }

    // ---- infrastructure (sanitised: never carries a raw exception)
    data class StorageFailure(val reason: String) : DomainError() {
        override val message get() = "Could not read or write local data: $reason"
    }
}

/** Thrown only by low-level pure helpers (e.g. [com.daraza.app.domain.model.Money] on overflow). Public APIs convert it to a [DomainResult.Failure]. */
class DomainException(val error: DomainError) : RuntimeException(error.message)

sealed interface DomainResult<out T> {
    data class Success<out T>(val value: T) : DomainResult<T>
    data class Failure(val error: DomainError) : DomainResult<Nothing>
}

fun <T> T.asSuccess(): DomainResult<T> = DomainResult.Success(this)
fun DomainError.asFailure(): DomainResult.Failure = DomainResult.Failure(this)

inline fun <T, R> DomainResult<T>.map(transform: (T) -> R): DomainResult<R> = when (this) {
    is DomainResult.Success -> DomainResult.Success(transform(value))
    is DomainResult.Failure -> this
}

inline fun <T, R> DomainResult<T>.flatMap(transform: (T) -> DomainResult<R>): DomainResult<R> = when (this) {
    is DomainResult.Success -> transform(value)
    is DomainResult.Failure -> this
}

fun <T> DomainResult<T>.getOrNull(): T? = (this as? DomainResult.Success)?.value
fun <T> DomainResult<T>.errorOrNull(): DomainError? = (this as? DomainResult.Failure)?.error
fun <T> DomainResult<T>.getOrThrow(): T = when (this) {
    is DomainResult.Success -> value
    is DomainResult.Failure -> throw DomainException(error)
}

/** Runs [block], turning a thrown [DomainException] (or arithmetic overflow) into a Failure. */
inline fun <T> domainCatching(block: () -> T): DomainResult<T> = try {
    DomainResult.Success(block())
} catch (e: DomainException) {
    DomainResult.Failure(e.error)
} catch (e: ArithmeticException) {
    DomainResult.Failure(DomainError.FinancialOverflow)
}
