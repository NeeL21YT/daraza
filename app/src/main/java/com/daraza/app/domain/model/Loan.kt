package com.daraza.app.domain.model

import java.time.Instant
import java.time.LocalDate

enum class LoanType { FIXED_TERM, OPEN_ENDED }

enum class LoanStatus { DRAFT, ACTIVE, MATURED, OVERDUE, SETTLED, CANCELLED }

/**
 * A sum of money lent to a [Borrower].
 *
 * The persisted [status] is a cache of the lifecycle; the authoritative status for any date is
 * computed by `LoanMaturityCalculator`, so a loan never becomes settled merely because a date passed.
 *
 * @property version incremented on every change, used for optimistic concurrency.
 */
data class Loan(
    val id: String,
    val borrowerId: String,
    val principal: Money,
    val lendingDate: LocalDate,
    val loanType: LoanType,
    val maturityDate: LocalDate?,
    val interestConfigurationId: String,
    val status: LoanStatus,
    val notes: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 0,
) {
    val currencyCode: String get() = principal.currencyCode
}

data class NewLoan(
    val borrowerId: String,
    val principal: Money,
    val lendingDate: LocalDate,
    val loanType: LoanType,
    val maturityDate: LocalDate? = null,
    val interestConfigurationId: String,
    val notes: String? = null,
    /** DRAFT or ACTIVE. DRAFT loans accrue no interest and accept no repayments until activated. */
    val status: LoanStatus = LoanStatus.ACTIVE,
)
