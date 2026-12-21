package com.daraza.app.ai.action

import com.daraza.app.ai.query.rateLabel
import com.daraza.app.ai.AiStrings
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanEdit
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface ExecutionResult {
    val message: String

    data class LoanCreated(
        val loanId: String,
        val borrowerName: String,
        val principal: Money,
        val owedToday: Money,
        val alreadyRecorded: Boolean,
        val hindi: Boolean = false,
    ) : ExecutionResult {
        override val message get() = if (!hindi) {
            (if (alreadyRecorded) "This loan was already recorded. " else "Loan created. ") +
                "${borrowerName} owes ${owedToday.formatInr()} today (${principal.formatInr()} lent)."
        } else {
            (if (alreadyRecorded) "यह कर्ज़ पहले ही दर्ज हो चुका था। " else "कर्ज़ बन गया। ") +
                "आज ${borrowerName} पर ${owedToday.formatInr()} बकाया हैं (${principal.formatInr()} दिए गए)।"
        }
    }

    data class RepaymentRecorded(
        val loanId: String,
        val repaymentId: String,
        val borrowerName: String,
        val amount: Money,
        val toInterest: Money,
        val toPrincipal: Money,
        val remaining: Money,
        val alreadyRecorded: Boolean,
        val hindi: Boolean = false,
    ) : ExecutionResult {
        override val message get() = if (!hindi) {
            (if (alreadyRecorded) "This repayment was already recorded. " else "Repayment recorded. ") +
                "${amount.formatInr()} received: ${toInterest.formatInr()} to interest and ${toPrincipal.formatInr()} to principal. " +
                if (remaining.isZero) "The loan is fully paid." else "${borrowerName} still owes ${remaining.formatInr()}."
        } else {
            (if (alreadyRecorded) "यह भुगतान पहले ही दर्ज हो चुका था। " else "भुगतान दर्ज हुआ। ") +
                "${amount.formatInr()} प्राप्त हुए: ${toInterest.formatInr()} ब्याज में और ${toPrincipal.formatInr()} मूलधन में। " +
                if (remaining.isZero) "यह कर्ज़ पूरी तरह चुकता हो गया।" else "${borrowerName} पर अभी ${remaining.formatInr()} बकाया हैं।"
        }
    }

    data class BorrowerAdded(
        val borrowerId: String,
        val name: String,
        val alreadyRecorded: Boolean,
        val hindi: Boolean = false,
    ) : ExecutionResult {
        override val message get() = if (!hindi) {
            if (alreadyRecorded) "$name was already added." else "$name was added to your borrowers."
        } else {
            if (alreadyRecorded) "$name पहले ही जोड़े जा चुके थे।" else "$name को आपके उधारकर्ताओं में जोड़ दिया गया।"
        }
    }

    data class LoanUpdated(
        val loanId: String,
        val borrowerName: String,
        val summary: String,
        val alreadyRecorded: Boolean,
        val hindi: Boolean = false,
    ) : ExecutionResult {
        override val message get() = if (!hindi) {
            if (alreadyRecorded) "This loan change was already saved. $summary" else "Loan updated. $summary"
        } else {
            if (alreadyRecorded) "यह बदलाव पहले ही सेव हो चुका था। $summary" else "कर्ज़ अपडेट हुआ। $summary"
        }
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
    private val isHindi: suspend () -> Boolean = { false },
) {
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun confirm(action: ProposedAction, forceHindi: Boolean? = null): ExecutionResult {
        if (!inFlight.add(action.id)) return ExecutionResult.InProgress
        val hi = forceHindi ?: (isHindi() || AiStrings.containsDevanagari(action.card.title))
        return try {
            when (action) {
                is AddBorrowerAction -> addBorrower(action, hi)
                is CreateLoanAction -> createLoan(action, hi)
                is EditLoanAction -> editLoan(action, hi)
                is RecordRepaymentAction -> recordRepayment(action, hi)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ExecutionResult.Failed(AiStrings.tr(hi, "Something went wrong and nothing was saved. Please try again.", "कुछ गलत हो गया और कुछ भी सेव नहीं हुआ। कृपया फिर प्रयास करें।"))
        } finally {
            inFlight.remove(action.id)
        }
    }

    private suspend fun addBorrower(a: AddBorrowerAction, hi: Boolean): ExecutionResult {
        val id = borrowerIdFor(a.id)
        val existed = borrowers.getBorrower(id) is DomainResult.Success
        return when (val r = borrowers.createBorrower(NewBorrower(a.name, a.phoneNumber, id = id))) {
            is DomainResult.Success -> ExecutionResult.BorrowerAdded(r.value.id, r.value.name, existed, hi)
            is DomainResult.Failure -> ExecutionResult.Failed(AiStrings.domainError(r.error, hi))
        }
    }

    private suspend fun createLoan(a: CreateLoanAction, hi: Boolean): ExecutionResult {
        val today = ledger.today
        val existing = loans.getLoan(a.id)
        val borrowerId: String
        if (existing is DomainResult.Success) {
            borrowerId = existing.value.borrowerId
        } else if (a.borrowerId != null) {
            borrowerId = a.borrowerId
        } else {
            val name = a.newBorrowerName ?: return ExecutionResult.Failed(AiStrings.tr(hi, "The borrower is missing.", "उधारकर्ता की जानकारी नहीं मिली।"))
            // Deterministic id: if the loan step fails and the user retries, the same borrower is reused, never duplicated.
            val created = borrowers.createBorrower(NewBorrower(name, id = borrowerIdFor(a.id)))
            borrowerId = (created as? DomainResult.Success)?.value?.id ?: return ExecutionResult.Failed(AiStrings.domainError((created as DomainResult.Failure).error, hi))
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
            is DomainResult.Failure -> ExecutionResult.Failed(AiStrings.domainError(r.error, hi))
            is DomainResult.Success -> {
                val owed = (ledger.balanceOn(r.value.id, today) as? DomainResult.Success)?.value?.totalOutstanding ?: r.value.principal
                ExecutionResult.LoanCreated(r.value.id, a.borrowerName, r.value.principal, owed, alreadyRecorded = existing is DomainResult.Success, hindi = hi)
            }
        }
    }

    private suspend fun recordRepayment(a: RecordRepaymentAction, hi: Boolean): ExecutionResult {
        val already = ledger.repayments(a.loanId).firstOrNull { it.id == a.id }
        val saved = already ?: when (val r = repayments.recordRepayment(
            NewRepayment(a.loanId, Money.ofPaise(a.amountPaise), LocalDate.parse(a.date), PaymentMethod.CASH, notes = "Recorded with the assistant", id = a.id),
        )) {
            is DomainResult.Success -> r.value
            is DomainResult.Failure -> return ExecutionResult.Failed(AiStrings.domainError(r.error, hi))
        }
        if (a.principalBasis != null) {
            val detail = ledger.loanDetail(a.loanId)
            val cur = detail?.currentConfiguration
            if (detail != null && cur != null && !detail.loan.status.name.equals("SETTLED") && cur.principalBasis != a.principalBasis) {
                val repDate = LocalDate.parse(a.date)
                val effDate = if (repDate.isAfter(cur.effectiveDate)) repDate else cur.effectiveDate.plusDays(1)
                val basisConfig = cur.copy(
                    id = "basis-${a.id}",
                    principalBasis = a.principalBasis,
                    effectiveDate = effDate,
                    createdAt = Instant.now(clock),
                )
                loans.changeInterestConfiguration(a.loanId, basisConfig)
            }
        }
        val remaining = (ledger.balanceOn(a.loanId, ledger.today) as? DomainResult.Success)?.value?.totalOutstanding ?: Money.ZERO
        return ExecutionResult.RepaymentRecorded(a.loanId, saved.id, a.borrowerName, saved.amount, saved.allocationToInterest, saved.allocationToPrincipal, remaining, already != null, hi)
    }

    private suspend fun editLoan(a: EditLoanAction, hi: Boolean): ExecutionResult {
        val detail = ledger.loanDetail(a.loanId) ?: return ExecutionResult.Failed(AiStrings.tr(hi, "That loan could not be found.", "वह कर्ज़ नहीं मिल सका।"))
        val loan = detail.loan
        val wantTermsChange = (a.newPrincipalPaise != null && a.newPrincipalPaise != a.currentPrincipalPaise) ||
            a.clearMaturityDate ||
            (a.newMaturityDate != null && a.newMaturityDate != a.currentMaturityDate)
        val wantRateChange = a.newRate != null && (
            a.newRate != a.currentRate ||
                (a.newRatePeriod ?: a.currentRatePeriod) != a.currentRatePeriod ||
                a.newCustomPeriodDays != a.currentCustomPeriodDays
            )

        val targetPrincipal = a.newPrincipalPaise ?: loan.principal.amountInPaise
        val targetMaturity = if (a.clearMaturityDate) null else a.newMaturityDate?.let(LocalDate::parse) ?: loan.maturityDate
        val targetType = if (a.clearMaturityDate) LoanType.OPEN_ENDED else if (targetMaturity != null) LoanType.FIXED_TERM else a.currentLoanType

        val termsAlreadyApplied = !wantTermsChange || (
            loan.version > a.expectedVersion &&
                loan.principal.amountInPaise == targetPrincipal &&
                loan.maturityDate == targetMaturity &&
                loan.loanType == targetType
            )

        val cfgId = rateConfigIdFor(a.id)
        val existingConfigs = (loans.getInterestConfigurations(a.loanId) as? DomainResult.Success)?.value.orEmpty()
        val rateAlreadyApplied = !wantRateChange || existingConfigs.any { it.id == cfgId }

        if (termsAlreadyApplied && rateAlreadyApplied) {
            return ExecutionResult.LoanUpdated(a.loanId, a.borrowerName, buildUpdateSummary(a, hi), alreadyRecorded = true, hindi = hi)
        }

        if (wantTermsChange && !termsAlreadyApplied) {
            val edit = LoanEdit(
                loanId = a.loanId,
                expectedVersion = a.expectedVersion,
                principal = Money.ofPaise(targetPrincipal),
                loanType = targetType,
                maturityDate = targetMaturity,
                notes = loan.notes,
            )
            when (val r = loans.updateLoan(edit)) {
                is DomainResult.Failure -> return ExecutionResult.Failed(AiStrings.domainError(r.error, hi))
                is DomainResult.Success -> Unit
            }
        }

        if (wantRateChange && !rateAlreadyApplied) {
            val curCfg = detail.currentConfiguration
            val newPeriod = a.newRatePeriod ?: curCfg.ratePeriod
            val nextCfg = curCfg.copy(
                id = cfgId,
                rate = BigDecimal(a.newRate),
                ratePeriod = newPeriod,
                customPeriodDays = if (newPeriod == com.daraza.app.domain.model.InterestRatePeriod.CUSTOM) {
                    a.newCustomPeriodDays ?: curCfg.customPeriodDays
                } else null,
                effectiveDate = a.rateEffectiveDate?.let(LocalDate::parse) ?: ledger.today,
                createdAt = Instant.now(clock),
            )
            when (val r = loans.changeInterestConfiguration(a.loanId, nextCfg)) {
                is DomainResult.Failure -> return ExecutionResult.Failed(AiStrings.domainError(r.error, hi))
                is DomainResult.Success -> Unit
            }
        }

        return ExecutionResult.LoanUpdated(a.loanId, a.borrowerName, buildUpdateSummary(a, hi), alreadyRecorded = false, hindi = hi)
    }

    private fun buildUpdateSummary(a: EditLoanAction, hi: Boolean): String = buildList {
        a.newPrincipalPaise?.takeIf { it != a.currentPrincipalPaise }?.let {
            add(AiStrings.tr(hi, "amount changed to ${Money.ofPaise(it).formatInr()}", "राशि बदलकर ${Money.ofPaise(it).formatInr()} हो गई"))
        }
        a.newRate?.let { rate ->
            val p = a.newRatePeriod ?: a.currentRatePeriod
            val d = if (p == com.daraza.app.domain.model.InterestRatePeriod.CUSTOM) a.newCustomPeriodDays ?: a.currentCustomPeriodDays else null
            if (rate != a.currentRate || p != a.currentRatePeriod || d != a.currentCustomPeriodDays) {
                val eff = a.rateEffectiveDate?.let { raw ->
                    val dFmt = DateFormatter.format(LocalDate.parse(raw), hi)
                    AiStrings.tr(hi, " from $dFmt", " ($dFmt से)")
                }.orEmpty()
                val label = AiStrings.rateLabel(BigDecimal(rate), p, d, hi)
                add(AiStrings.tr(hi, "interest changed to $label$eff", "ब्याज दर बदलकर $label$eff हो गई"))
            }
        }
        if (a.clearMaturityDate && a.currentMaturityDate != null) {
            add(AiStrings.tr(hi, "switched to open-ended (no fixed due date)", "अनिश्चित अवधि कर दिया गया (कोई तय तिथि नहीं)"))
        } else a.newMaturityDate?.takeIf { it != a.currentMaturityDate }?.let {
            val dFmt = DateFormatter.format(LocalDate.parse(it), hi)
            add(AiStrings.tr(hi, "due date changed to $dFmt", "अंतिम तिथि बदलकर $dFmt हो गई"))
        }
    }.joinToString(", ").let { changes ->
        if (changes.isEmpty()) AiStrings.tr(hi, "${a.borrowerName}'s loan was updated.", "${a.borrowerName} का कर्ज़ अपडेट हो गया।")
        else AiStrings.tr(hi, "${a.borrowerName}'s loan: $changes.", "${a.borrowerName} का कर्ज़: $changes।")
    }

    private fun borrowerIdFor(actionId: String): String = UUID.nameUUIDFromBytes("daraza-borrower:$actionId".toByteArray()).toString()
    private fun rateConfigIdFor(actionId: String): String = UUID.nameUUIDFromBytes("daraza-rate:$actionId".toByteArray()).toString()
}
