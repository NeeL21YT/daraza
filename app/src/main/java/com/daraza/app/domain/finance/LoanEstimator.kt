package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import java.time.Instant
import java.time.LocalDate

enum class EstimateHorizon { AT_MATURITY, AFTER_1_MONTH, AFTER_3_MONTHS, AFTER_1_YEAR }

data class EstimatePoint(
    val horizon: EstimateHorizon,
    val date: LocalDate,
    val interest: Money,
    val totalOutstanding: Money,
)

/**
 * An ILLUSTRATION of what a loan's terms would produce if nothing is repaid, shown on the review step before the loan exists.
 * It runs the real engine on a throwaway in-memory loan; nothing is stored. It is an estimate, not a promise:
 * interest on an open-ended or compounding loan depends on when and how much is repaid.
 */
object LoanEstimator {

    fun estimate(
        principal: Money,
        lendingDate: LocalDate,
        loanType: LoanType,
        maturityDate: LocalDate?,
        configuration: InterestConfiguration,
    ): DomainResult<List<EstimatePoint>> {
        val loan = Loan(
            id = "estimate", borrowerId = "estimate", principal = principal, lendingDate = lendingDate, loanType = loanType,
            maturityDate = maturityDate, interestConfigurationId = configuration.id, status = LoanStatus.ACTIVE,
            createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        val snapshot = LoanSnapshot(loan, listOf(configuration), emptyList())
        val points: List<Pair<EstimateHorizon, LocalDate>> =
            if (loanType == LoanType.FIXED_TERM && maturityDate != null) {
                listOf(EstimateHorizon.AT_MATURITY to maturityDate)
            } else {
                listOf(
                    EstimateHorizon.AFTER_1_MONTH to lendingDate.plusMonths(1),
                    EstimateHorizon.AFTER_3_MONTHS to lendingDate.plusMonths(3),
                    EstimateHorizon.AFTER_1_YEAR to lendingDate.plusYears(1),
                )
            }
        val result = ArrayList<EstimatePoint>()
        for ((horizon, date) in points) {
            val balance = LoanBalanceCalculator.calculate(snapshot, date)
            balance.errorOrNull()?.let { return DomainResult.Failure(it) }
            val b = balance.getOrThrow()
            result += EstimatePoint(horizon, date, b.totalInterest, b.totalOutstanding)
        }
        return result.asSuccess()
    }
}
