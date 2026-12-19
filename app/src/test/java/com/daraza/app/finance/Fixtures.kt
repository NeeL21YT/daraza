package com.daraza.app.finance

import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestAdjustment
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentAllocation
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/** Shared builders. All dates and amounts are fixed: nothing here reads a clock. */
object Fx {
    val T0: Instant = Instant.parse("2027-01-01T00:00:00Z")
    const val LOAN_ID = "loan-1"

    /** Rupees as paise, e.g. rs(10_000) = 1_000_000. */
    fun rs(rupees: Long): Long = rupees * 100

    fun d(iso: String): LocalDate = LocalDate.parse(iso)

    fun config(
        rate: String,
        lending: String,
        period: InterestRatePeriod = InterestRatePeriod.MONTHLY,
        comp: CompoundingFrequency = CompoundingFrequency.NONE,
        conv: DayCountConvention = InterestConfiguration.defaultDayCountFor(period),
        custom: Int? = null,
        overdue: String? = null,
        allocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
        id: String = "cfg-1",
        effective: String = lending,
    ) = InterestConfiguration(
        id = id,
        calculationType = if (comp == CompoundingFrequency.NONE) InterestCalculationType.SIMPLE else InterestCalculationType.COMPOUND,
        rate = BigDecimal(rate),
        ratePeriod = period,
        customPeriodDays = custom,
        dayCountConvention = conv,
        compoundingFrequency = comp,
        repaymentAllocation = allocation,
        overdueRateEnabled = overdue != null,
        overdueRate = overdue?.let { BigDecimal(it) },
        effectiveDate = d(effective),
        createdAt = T0,
    )

    fun loan(
        principalPaise: Long,
        lending: String,
        type: LoanType = LoanType.OPEN_ENDED,
        maturity: String? = null,
        status: LoanStatus = LoanStatus.ACTIVE,
        id: String = LOAN_ID,
        currency: String = "INR",
    ) = Loan(
        id = id,
        borrowerId = "borrower-1",
        principal = Money(principalPaise, currency),
        lendingDate = d(lending),
        loanType = type,
        maturityDate = maturity?.let { d(it) },
        interestConfigurationId = "cfg-1",
        status = status,
        createdAt = T0,
        updatedAt = T0,
    )

    /** A stored repayment with its permanent allocation. [seq] orders same-date entries by recording time. */
    fun repayment(
        id: String,
        date: String,
        interestPaise: Long,
        principalPaise: Long,
        seq: Long = 0,
        loanId: String = LOAN_ID,
        reversedAtSeq: Long? = null,
    ) = Repayment(
        id = id,
        loanId = loanId,
        amount = Money(interestPaise + principalPaise),
        repaymentDate = d(date),
        allocationToInterest = Money(interestPaise),
        allocationToPrincipal = Money(principalPaise),
        paymentMethod = PaymentMethod.CASH,
        createdAt = T0.plusSeconds(seq),
        updatedAt = T0.plusSeconds(seq),
        reversedAt = reversedAtSeq?.let { T0.plusSeconds(it) },
    )

    fun adjustment(id: String, date: String, amountPaise: Long, seq: Long = 0, reversedAtSeq: Long? = null) = InterestAdjustment(
        transactionId = id,
        loanId = LOAN_ID,
        amount = Money(amountPaise),
        effectiveDate = d(date),
        recordedAt = T0.plusSeconds(seq),
        reversedAt = reversedAtSeq?.let { T0.plusSeconds(it) },
        reason = "test",
    )

    fun snapshot(loan: Loan, vararg configs: InterestConfiguration, repayments: List<Repayment> = emptyList(), adjustments: List<InterestAdjustment> = emptyList()) =
        LoanSnapshot(loan, configs.toList(), repayments, adjustments)

    /** Value a loan on [asOf]. Calculation type is SIMPLE unless a compounding frequency is given. */
    fun balance(
        principalPaise: Long,
        lending: String,
        asOf: String,
        rate: String,
        period: InterestRatePeriod = InterestRatePeriod.MONTHLY,
        comp: CompoundingFrequency = CompoundingFrequency.NONE,
        conv: DayCountConvention = InterestConfiguration.defaultDayCountFor(period),
        custom: Int? = null,
        type: LoanType = LoanType.OPEN_ENDED,
        maturity: String? = null,
        overdue: String? = null,
        repayments: List<Repayment> = emptyList(),
        adjustments: List<InterestAdjustment> = emptyList(),
        status: LoanStatus = LoanStatus.ACTIVE,
    ): LoanBalance {
        val cfg = config(rate, lending, period, comp, conv, custom, overdue)
        val l = loan(principalPaise, lending, type, maturity, status)
        return LoanBalanceCalculator.calculate(snapshot(l, cfg, repayments = repayments, adjustments = adjustments), d(asOf)).getOrThrow()
    }
}
