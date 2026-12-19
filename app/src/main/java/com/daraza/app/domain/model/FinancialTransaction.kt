package com.daraza.app.domain.model

import java.time.Instant
import java.time.LocalDate

enum class TransactionType {
    LOAN_CREATED,
    REPAYMENT_RECEIVED,
    INTEREST_ACCRUED,
    INTEREST_CAPITALIZED,
    INTEREST_RATE_CHANGED,
    LOAN_MATURED,
    LOAN_OVERDUE,
    LOAN_SETTLED,
    ADJUSTMENT,
    REVERSAL,
}

/**
 * One immutable line of a loan's audit trail. Rows are only ever appended: the database rejects
 * UPDATE and DELETE. A correction is a [TransactionType.REVERSAL] pointing at the entry it cancels
 * ([relatedTransactionId]) plus a new replacement entry.
 *
 * [effectiveDate] is when it happened in the real world; [recordedAt] is when it was entered.
 * Amounts are non-negative magnitudes, except [TransactionType.ADJUSTMENT] where the sign means
 * "interest increased" (+) or "interest waived" (−).
 */
data class FinancialTransaction(
    val id: String,
    val loanId: String,
    val type: TransactionType,
    val amount: Money,
    val effectiveDate: LocalDate,
    val recordedAt: Instant,
    val description: String,
    val relatedTransactionId: String? = null,
    val metadata: Map<String, String> = emptyMap(),
)

/** A signed manual change to the interest owed on a loan (the only sanctioned way to alter historical interest). */
data class InterestAdjustment(
    val transactionId: String,
    val loanId: String,
    /** Positive adds interest, negative waives interest. */
    val amount: Money,
    val effectiveDate: LocalDate,
    val recordedAt: Instant,
    val reversedAt: Instant? = null,
    val reason: String,
)
