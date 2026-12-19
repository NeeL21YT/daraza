package com.daraza.app.domain.model

import java.time.LocalDate

/**
 * What a repayment WOULD do, computed by the Stage 2 engine (`LoanOperations` + `RepaymentAllocator`) without saving anything.
 * The repayment screen shows this before the user confirms; nothing is calculated in the UI.
 */
data class RepaymentPreview(
    val repaymentDate: LocalDate,
    val amount: Money,
    val allocationPolicy: RepaymentAllocation,
    val outstandingPrincipalBefore: Money,
    val outstandingInterestBefore: Money,
    val toInterest: Money,
    val toPrincipal: Money,
    val remainingPrincipal: Money,
    val remainingInterest: Money,
    val remainingTotal: Money,
    /** True when this repayment leaves nothing owed, i.e. it settles the loan. */
    val settlesLoan: Boolean,
)
