package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.error.flatMap
import com.daraza.app.domain.model.InterestAdjustment
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.Repayment
import java.time.Instant
import java.time.LocalDate

/** A validated, fully allocated repayment ready to be stored, plus the numbers needed to write its ledger entries. */
data class PreparedRepayment(
    val repayment: Repayment,
    val balanceBefore: LoanBalance,
    val balanceAfter: LoanBalance,
    val eventResult: EventResult,
    /** True when this repayment leaves nothing owed. */
    val settlesLoan: Boolean,
)

data class PreparedAdjustment(
    val adjustment: InterestAdjustment,
    val balanceBefore: LoanBalance,
    val balanceAfter: LoanBalance,
    val eventResult: EventResult,
)

/**
 * Pure business rules for changing a loan's financial history. Repositories only persist what this
 * object prepares, so every rule is unit-testable without a database.
 *
 * ## Ordering rule (keeps recorded allocations valid)
 * A repayment's interest/principal split is permanent, so it depends on everything before it. Therefore:
 *  - a new entry may not be dated before the latest existing entry (reverse the later ones first);
 *  - only the most recent active entry can be reversed.
 * Entries on the SAME date are allowed and applied in the order they were recorded.
 */
object LoanOperations {

    fun prepareRepayment(
        snapshot: LoanSnapshot,
        request: NewRepayment,
        newId: String,
        recordedAt: Instant,
        today: LocalDate,
    ): DomainResult<PreparedRepayment> {
        val loan = snapshot.loan
        val date = request.repaymentDate
        checkOpen(snapshot).let { if (it != null) return it.asFailure() }
        if (request.amount.currencyCode != loan.currencyCode) {
            return DomainError.CurrencyMismatch(loan.currencyCode, request.amount.currencyCode).asFailure()
        }
        if (!request.amount.isPositive) return DomainError.InvalidRepaymentAmount(request.amount.amountInPaise).asFailure()
        checkDate(snapshot, date, today)?.let { return it.asFailure() }

        return LoanBalanceCalculator.calculate(snapshot, date).flatMap { before ->
            val policy = snapshot.configurations().last { !it.effectiveDate.isAfter(date) }.repaymentAllocation
            RepaymentAllocator.allocate(policy, request.amount, before.totalInterest, before.outstandingPrincipal).flatMap { split ->
                val repayment = Repayment(
                    id = newId,
                    loanId = loan.id,
                    amount = request.amount,
                    repaymentDate = date,
                    allocationToInterest = split.interest,
                    allocationToPrincipal = split.principal,
                    paymentMethod = request.paymentMethod,
                    reference = request.reference?.trim()?.takeIf { it.isNotEmpty() },
                    notes = request.notes?.trim()?.takeIf { it.isNotEmpty() },
                    createdAt = recordedAt,
                    updatedAt = recordedAt,
                )
                val after = snapshot.copy(repayments = snapshot.repayments + repayment)
                replay(after, newId, date).flatMap { (balanceAfter, eventResult) ->
                    PreparedRepayment(repayment, before, balanceAfter, eventResult, balanceAfter.totalOutstanding.isZero).asSuccess()
                }
            }
        }
    }

    fun prepareAdjustment(
        snapshot: LoanSnapshot,
        transactionId: String,
        amount: Money,
        effectiveDate: LocalDate,
        reason: String,
        recordedAt: Instant,
        today: LocalDate,
    ): DomainResult<PreparedAdjustment> {
        val loan = snapshot.loan
        checkOpen(snapshot)?.let { return it.asFailure() }
        if (amount.currencyCode != loan.currencyCode) return DomainError.CurrencyMismatch(loan.currencyCode, amount.currencyCode).asFailure()
        if (amount.isZero) return DomainError.InvalidAdjustment("the adjustment amount cannot be zero").asFailure()
        if (reason.isBlank()) return DomainError.InvalidAdjustment("a reason is required").asFailure()
        checkDate(snapshot, effectiveDate, today)?.let { return it.asFailure() }

        return LoanBalanceCalculator.calculate(snapshot, effectiveDate).flatMap { before ->
            if (amount.isNegative && (-amount) > before.totalInterest) {
                return@flatMap DomainError.InvalidAdjustment("cannot waive more interest than is owed (${before.totalInterest.amountInPaise} paise)").asFailure()
            }
            val adjustment = InterestAdjustment(transactionId, loan.id, amount, effectiveDate, recordedAt, null, reason.trim())
            val after = snapshot.copy(adjustments = snapshot.adjustments + adjustment)
            replay(after, transactionId, effectiveDate).flatMap { (balanceAfter, eventResult) ->
                PreparedAdjustment(adjustment, before, balanceAfter, eventResult).asSuccess()
            }
        }
    }

    /** Only the most recent active entry (repayment or adjustment) may be reversed. */
    fun checkReversible(snapshot: LoanSnapshot, entryId: String): DomainError? {
        val events = snapshot.events()
        val index = events.indexOfFirst { it.id == entryId }
        if (index < 0) return DomainError.ReversalNotAllowed("this entry is not active (already reversed or unknown)")
        if (index != events.lastIndex) {
            return DomainError.ReversalNotAllowed("later entries depend on it; reverse the most recent entry first")
        }
        return null
    }

    private fun checkOpen(snapshot: LoanSnapshot): DomainError? {
        val loan = snapshot.loan
        return when (loan.status) {
            LoanStatus.SETTLED -> DomainError.LoanAlreadySettled(loan.id)
            LoanStatus.DRAFT, LoanStatus.CANCELLED -> DomainError.LoanNotActive(loan.id, loan.status.name)
            else -> null
        }
    }

    private fun checkDate(snapshot: LoanSnapshot, date: LocalDate, today: LocalDate): DomainError? {
        val lending = snapshot.loan.lendingDate
        if (date.isBefore(lending)) return DomainError.DateBeforeLendingDate(date, lending)
        if (date.isAfter(today)) return DomainError.DateInFuture(date, today)
        val latest = snapshot.events().lastOrNull()
        if (latest != null && date.isBefore(latest.date)) return DomainError.OutOfOrderEntry(date, latest.date)
        return null
    }

    /** Re-values the loan with the new entry included, proves the new entry sorts last, and returns its event result. */
    private fun replay(snapshot: LoanSnapshot, entryId: String, date: LocalDate): DomainResult<Pair<LoanBalance, EventResult>> {
        val events = snapshot.events()
        if (events.lastOrNull()?.id != entryId) {
            return DomainError.InconsistentHistory("the new entry would not be the latest entry").asFailure()
        }
        val loan = snapshot.loan
        val input = AccrualInput(
            lendingDate = loan.lendingDate,
            principalInPaise = loan.principal.amountInPaise,
            loanType = loan.loanType,
            maturityDate = loan.maturityDate,
            configurations = snapshot.configurations(),
            events = events,
            asOfDate = date,
        )
        return InterestAccrualEngine.accrue(input).flatMap { result ->
            val eventResult = result.eventResults.last { it.eventId == entryId }
            LoanBalanceCalculator.calculate(snapshot, date).flatMap { balance -> (balance to eventResult).asSuccess() }
        }
    }
}
