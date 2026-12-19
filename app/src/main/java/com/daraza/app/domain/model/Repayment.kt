package com.daraza.app.domain.model

import java.time.Instant
import java.time.LocalDate

enum class PaymentMethod { CASH, UPI, BANK_TRANSFER, OTHER }

/**
 * Money received from a borrower. The split between interest and principal is computed once,
 * when the repayment is recorded, and stored permanently: later changes to configuration never
 * rewrite it. A wrong entry is corrected by reversal ([reversedAt]) and a new replacement, never by editing.
 */
data class Repayment(
    val id: String,
    val loanId: String,
    val amount: Money,
    val repaymentDate: LocalDate,
    val allocationToInterest: Money,
    val allocationToPrincipal: Money,
    val paymentMethod: PaymentMethod,
    val reference: String? = null,
    val notes: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    /** Non-null once reversed. A reversed repayment is excluded from all balances. */
    val reversedAt: Instant? = null,
) {
    val isReversed: Boolean get() = reversedAt != null
}

data class NewRepayment(
    val loanId: String,
    val amount: Money,
    val repaymentDate: LocalDate,
    val paymentMethod: PaymentMethod = PaymentMethod.CASH,
    val reference: String? = null,
    val notes: String? = null,
    /**
     * Optional client-generated id that makes recording idempotent: submitting the same request twice (a double tap,
     * a retry) returns the repayment already stored instead of creating a second one.
     */
    val id: String? = null,
)

/** How a repayment is split. Always sums exactly to the repayment amount. */
data class RepaymentSplit(val interest: Money, val principal: Money) {
    val total: Money get() = interest + principal
}
