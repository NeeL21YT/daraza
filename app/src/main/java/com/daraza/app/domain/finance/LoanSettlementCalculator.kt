package com.daraza.app.domain.finance

import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.RepaymentSplit

/** What it takes to close a loan on a given date. Settlement is always an explicit act; time alone never settles a loan. */
object LoanSettlementCalculator {

    /** The exact amount that settles the loan on [LoanBalance.asOfDate]. */
    fun settlementAmount(balance: LoanBalance): Money = balance.totalOutstanding

    /** The split of a full-settlement repayment: all interest owed, all principal outstanding (same under every allocation policy). */
    fun settlementSplit(balance: LoanBalance): RepaymentSplit =
        RepaymentSplit(interest = balance.totalInterest, principal = balance.outstandingPrincipal)

    fun isSettled(balance: LoanBalance): Boolean = balance.totalOutstanding.isZero
}
