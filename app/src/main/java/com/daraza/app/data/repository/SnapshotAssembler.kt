package com.daraza.app.data.repository

import com.daraza.app.data.local.FinancialTransactionEntity
import com.daraza.app.data.local.InterestConfigurationEntity
import com.daraza.app.data.local.LoanEntity
import com.daraza.app.data.local.MetadataCodec
import com.daraza.app.data.local.RepaymentEntity
import com.daraza.app.data.local.toDomain
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.model.InterestAdjustment
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.TransactionType
import java.time.Instant
import java.time.LocalDate

/**
 * Builds the pure-domain [LoanSnapshot] from stored rows. Used both for one-off reads inside transactions
 * (`LendingService`) and for the live portfolio flows, so both always agree on what a loan's history is.
 */
internal object SnapshotAssembler {

    fun assemble(
        loan: LoanEntity,
        configurations: List<InterestConfigurationEntity>,
        repayments: List<RepaymentEntity>,
        ledger: List<FinancialTransactionEntity>,
    ): LoanSnapshot {
        val domainLoan = loan.toDomain()
        val currency = domainLoan.currencyCode
        val reversedAt = HashMap<String, Long>()
        for (tx in ledger) {
            if (tx.transactionType == TransactionType.REVERSAL.name && tx.relatedTransactionId != null) {
                reversedAt[tx.relatedTransactionId] = tx.recordedAt
            }
        }
        val adjustments = ledger
            .filter { it.transactionType == TransactionType.ADJUSTMENT.name }
            .filter { MetadataCodec.decode(it.metadata)[LendingService.LedgerMeta.KIND] == LendingService.LedgerMeta.KIND_INTEREST }
            .map {
                InterestAdjustment(
                    transactionId = it.id,
                    loanId = loan.id,
                    amount = Money(it.amountPaise, currency),
                    effectiveDate = LocalDate.parse(it.effectiveDate),
                    recordedAt = Instant.ofEpochMilli(it.recordedAt),
                    reversedAt = reversedAt[it.id]?.let(Instant::ofEpochMilli),
                    reason = it.description,
                )
            }
        return LoanSnapshot(
            loan = domainLoan,
            configurations = configurations.map { it.toDomain() },
            repayments = repayments.map { it.toDomain(currency) },
            adjustments = adjustments,
        )
    }
}
