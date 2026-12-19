package com.daraza.app.ai.action

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.util.formatInr
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface ExecutionResult {
    val message: String

    data class LoanCreated(val loanId: String, val borrowerName: String, val principal: Money, val owedToday: Money, val alreadyRecorded: Boolean) : ExecutionResult {
        override val message get() = (if (alreadyRecorded) "This loan was already recorded. " else "Loan created. ") +
            "${borrowerName} owes ${owedToday.formatInr()} today (${principal.formatInr()} lent)."
    }

    data class RepaymentRecorded(
        val loanId: String, val repaymentId: String, val borrowerName: String, val amount: Money, val toInterest: Money, val toPrincipal: Money,
        val remaining: Money, val alreadyRecorded: Boolean,
    ) : ExecutionResult {
        override val message get() = (if (alreadyRecorded) "This repayment was already recorded. " else "Repayment recorded. ") +
            "${amount.formatInr()} received: ${toInterest.formatInr()} to interest and ${toPrincipal.formatInr()} to principal. " +
            if (remaining.isZero) "The loan is fully paid." else "${borrowerName} still owes ${remaining.formatInr()}."
    }

    data class BorrowerAdded(val borrowerId: String, val name: String, val alreadyRecorded: Boolean) : ExecutionResult {
        override val message get() = if (alreadyRecorded) "$name was already added." else "$name was added to your borrowers."
    }

    data object InProgress : ExecutionResult { override val message = "This action is already being saved." }
    data class Failed(override val message: String) : ExecutionResult
}

/**
 * The ONLY code path from an AI proposal to a change in the ledger, reachable only from the user's Confirm tap.
 * It calls the existing repositories (which validate, run the Stage 2 engine and write atomically) and nothing else.
 *
 *  - Idempotent: every proposal's id is the repository idempotency key (loan requestId, repayment id, borrower id), so a double
 *    tap, a retry or a restart after a crash can never create a second record; a repeat just reports "already recorded".
 *  - One at a time per proposal: a second Confirm while the first is still running returns [ExecutionResult.InProgress].
 *  - Never retried automatically, and never called from AI request code: an AI timeout cannot repeat a mutation.
 */
class FinancialActionCoordinator(
    private val borrowers: BorrowerRepository,
    private val loans: LoanRepository,
    private val repayments: RepaymentRepository,
    private val ledger: LedgerGateway,
    private val clock: Clock,
) {
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun confirm(action: ProposedAction): ExecutionResult {
        if (!inFlight.add(action.id)) return ExecutionResult.InProgress
        return try {
            when (action) {
                is AddBorrowerAction -> addBorrower(action)
                is CreateLoanAction -> createLoan(action)
                is RecordRepaymentAction -> recordRepayment(action)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ExecutionResult.Failed("Something went wrong and nothing was saved. Please try again.")
        } finally {
            inFlight.remove(action.id)
        }
    }

    private suspend fun addBorrower(a: AddBorrowerAction): ExecutionResult {
        val id = borrowerIdFor(a.id)
        val existed = borrowers.getBorrower(id) is DomainResult.Success
        return when (val r = borrowers.createBorrower(NewBorrower(a.name, a.phoneNumber, id = id))) {
            is DomainResult.Success -> ExecutionResult.BorrowerAdded(r.value.id, r.value.name, existed)
            is DomainResult.Failure -> ExecutionResult.Failed(r.error.message)
        }
    }

    private suspend fun createLoan(a: CreateLoanAction): ExecutionResult {
        val today = ledger.today
        val existing = loans.getLoan(a.id)
        val borrowerId: String
        if (existing is DomainResult.Success) {
            borrowerId = existing.value.borrowerId
        } else if (a.borrowerId != null) {
            borrowerId = a.borrowerId
        } else {
            val name = a.newBorrowerName ?: return ExecutionResult.Failed("The borrower is missing.")
            // Deterministic id: if the loan step fails and the user retries, the same borrower is reused, never duplicated.
            val created = borrowers.createBorrower(NewBorrower(name, id = borrowerIdFor(a.id)))
            borrowerId = (created as? DomainResult.Success)?.value?.id ?: return ExecutionResult.Failed((created as DomainResult.Failure).error.message)
        }
        val lending = LocalDate.parse(a.lendingDate)
        val config = InterestConfiguration(
            id = "draft", calculationType = a.calculationType, rate = java.math.BigDecimal(a.rate), ratePeriod = a.ratePeriod, customPeriodDays = a.customPeriodDays,
            dayCountConvention = InterestConfiguration.defaultDayCountFor(a.ratePeriod), compoundingFrequency = a.compounding,
            effectiveDate = lending, createdAt = Instant.now(clock),
        )
        val request = NewLoanRequest(
            requestId = a.id, borrowerId = borrowerId, principal = Money.ofPaise(a.principalPaise), lendingDate = lending, loanType = a.loanType,
            maturityDate = a.maturityDate?.let(LocalDate::parse), configuration = config,
        )
        return when (val r = loans.createLoanWithConfiguration(request)) {
            is DomainResult.Failure -> ExecutionResult.Failed(r.error.message)
            is DomainResult.Success -> {
                val owed = (ledger.balanceOn(r.value.id, today) as? DomainResult.Success)?.value?.totalOutstanding ?: r.value.principal
                ExecutionResult.LoanCreated(r.value.id, a.borrowerName, r.value.principal, owed, alreadyRecorded = existing is DomainResult.Success)
            }
        }
    }

    private suspend fun recordRepayment(a: RecordRepaymentAction): ExecutionResult {
        val already = ledger.repayments(a.loanId).firstOrNull { it.id == a.id }
        val saved = already ?: when (val r = repayments.recordRepayment(
            NewRepayment(a.loanId, Money.ofPaise(a.amountPaise), LocalDate.parse(a.date), PaymentMethod.CASH, notes = "Recorded with the assistant", id = a.id),
        )) {
            is DomainResult.Success -> r.value
            is DomainResult.Failure -> return ExecutionResult.Failed(r.error.message)
        }
        val remaining = (ledger.balanceOn(a.loanId, ledger.today) as? DomainResult.Success)?.value?.totalOutstanding ?: Money.ZERO
        return ExecutionResult.RepaymentRecorded(a.loanId, saved.id, a.borrowerName, saved.amount, saved.allocationToInterest, saved.allocationToPrincipal, remaining, already != null)
    }

    private fun borrowerIdFor(actionId: String): String = UUID.nameUUIDFromBytes("daraza-borrower:$actionId".toByteArray()).toString()
}
