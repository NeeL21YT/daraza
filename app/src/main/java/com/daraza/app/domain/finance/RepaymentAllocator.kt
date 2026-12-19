package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.RepaymentSplit
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Splits a repayment between interest and principal. The result always sums exactly to the amount,
 * never exceeds what is owed on either side, and is recorded permanently with the repayment.
 *
 *  - INTEREST_FIRST: interest due first, the rest to principal.
 *  - PRINCIPAL_FIRST: principal first, the rest to interest.
 *  - PROPORTIONAL: interest = amount × interestDue / (interestDue + principal), rounded HALF_UP to a paise
 *    (the only rounding here); principal gets the exact remainder. Then, if rounding pushed either side over its
 *    limit, the excess moves to the other side.
 *
 * Overpayment is not supported: an amount above interest + principal is rejected.
 */
object RepaymentAllocator {

    fun allocate(
        policy: RepaymentAllocation,
        amount: Money,
        interestDue: Money,
        principalOutstanding: Money,
    ): DomainResult<RepaymentSplit> {
        if (!amount.isPositive) return DomainError.InvalidRepaymentAmount(amount.amountInPaise).asFailure()
        if (interestDue.isNegative || principalOutstanding.isNegative) {
            return DomainError.InconsistentHistory("negative amount owed").asFailure()
        }
        val totalOwed = interestDue + principalOutstanding
        if (amount > totalOwed) {
            return DomainError.RepaymentExceedsBalance(amount.amountInPaise, totalOwed.amountInPaise).asFailure()
        }
        val zero = Money.zero(amount.currencyCode)
        val split = when (policy) {
            RepaymentAllocation.INTEREST_FIRST -> {
                val interest = amount.min(interestDue)
                RepaymentSplit(interest, amount - interest)
            }
            RepaymentAllocation.PRINCIPAL_FIRST -> {
                val principal = amount.min(principalOutstanding)
                RepaymentSplit(amount - principal, principal)
            }
            RepaymentAllocation.PROPORTIONAL -> {
                if (totalOwed.isZero) {
                    RepaymentSplit(zero, zero)
                } else {
                    val share = BigDecimal.valueOf(amount.amountInPaise)
                        .multiply(BigDecimal.valueOf(interestDue.amountInPaise))
                        .divide(BigDecimal.valueOf(totalOwed.amountInPaise), 0, RoundingMode.HALF_UP)
                        .longValueExact()
                    var interest = Money(share, amount.currencyCode)
                    var principal = amount - interest
                    if (interest > interestDue) {
                        principal += interest - interestDue
                        interest = interestDue
                    }
                    if (principal > principalOutstanding) {
                        interest += principal - principalOutstanding
                        principal = principalOutstanding
                    }
                    RepaymentSplit(interest, principal)
                }
            }
        }
        return split.asSuccess()
    }
}
