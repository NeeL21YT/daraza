package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.domainCatching
import com.daraza.app.domain.error.flatMap
import com.daraza.app.domain.model.InterestRatePeriod
import java.math.BigDecimal
import com.daraza.app.domain.model.EffectiveRate
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Money
import java.time.Instant
import java.time.LocalDate

/**
 * THE central balance API. Dashboard, assistant, reports and any future web client must all call this,
 * so every screen shows the same numbers.
 */
object LoanBalanceCalculator {

    /**
     * @param asOfDate the date to value the loan on (historical, today or future).
     * @param asKnownAt optional: value as the data was known at this instant (audit reconstruction).
     */
    fun calculate(snapshot: LoanSnapshot, asOfDate: LocalDate, asKnownAt: Instant? = null): DomainResult<LoanBalance> {
        val loan = snapshot.loan
        val currency = loan.currencyCode
        fun money(paise: Long) = Money(paise, currency)
        val configs = snapshot.configurations(asKnownAt)

        // DRAFT: nothing accrues and nothing can be repaid. CANCELLED: nothing is owed.
        if (loan.status == LoanStatus.DRAFT || loan.status == LoanStatus.CANCELLED) {
            val open = if (loan.status == LoanStatus.DRAFT) loan.principal else Money.zero(currency)
            return DomainResult.Success(emptyBalance(snapshot, asOfDate, open))
        }

        val input = AccrualInput(
            lendingDate = loan.lendingDate,
            principalInPaise = loan.principal.amountInPaise,
            loanType = loan.loanType,
            maturityDate = loan.maturityDate,
            configurations = configs,
            events = snapshot.events(asKnownAt),
            asOfDate = asOfDate,
        )
        return InterestAccrualEngine.accrue(input).flatMap { r ->
            domainCatching {
                val capitalized = money(r.capitalizedInterest)
                val accrued = money(r.accruedInterest)
                val totalInterest = capitalized + accrued
                val outstandingPrincipal = money(r.outstandingPrincipal)
                val totalOutstanding = outstandingPrincipal + totalInterest
                val status = LoanMaturityCalculator.statusAsOf(
                    storedStatus = loan.status,
                    loanType = loan.loanType,
                    maturityDate = loan.maturityDate,
                    asOf = asOfDate,
                    totalOutstandingInPaise = totalOutstanding.amountInPaise,
                )
                LoanBalance(
                    loanId = loan.id,
                    asOfDate = asOfDate,
                    principal = loan.principal,
                    outstandingPrincipal = outstandingPrincipal,
                    accruedInterest = accrued,
                    capitalizedInterest = capitalized,
                    totalInterest = totalInterest,
                    interestPaid = money(r.interestPaid),
                    totalRepayments = money(Math.addExact(r.interestPaid, r.principalPaid)),
                    totalOutstanding = totalOutstanding,
                    amountOverdue = if (status == LoanStatus.OVERDUE) totalOutstanding else Money.zero(currency),
                    maturityDate = loan.maturityDate,
                    status = status,
                    lastAccrualDate = asOfDate,
                    nextCompoundingDate = r.nextCompoundingDate,
                    effectiveRate = r.effectiveRate,
                )
            }
        }
    }

    private fun emptyBalance(snapshot: LoanSnapshot, asOf: LocalDate, outstandingPrincipal: Money): LoanBalance {
        val loan = snapshot.loan
        val zero = Money.zero(loan.currencyCode)
        val cfg = snapshot.configurations.minByOrNull { it.effectiveDate }
        return LoanBalance(
            loanId = loan.id,
            asOfDate = asOf,
            principal = loan.principal,
            outstandingPrincipal = outstandingPrincipal,
            accruedInterest = zero,
            capitalizedInterest = zero,
            totalInterest = zero,
            interestPaid = zero,
            totalRepayments = zero,
            totalOutstanding = outstandingPrincipal,
            amountOverdue = zero,
            maturityDate = loan.maturityDate,
            status = loan.status,
            lastAccrualDate = asOf,
            nextCompoundingDate = null,
            effectiveRate = EffectiveRate(
                ratePercent = cfg?.rate ?: BigDecimal.ZERO,
                ratePeriod = cfg?.ratePeriod ?: InterestRatePeriod.MONTHLY,
                customPeriodDays = cfg?.customPeriodDays,
                isOverdueRate = false,
            ),
        )
    }
}
