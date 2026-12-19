package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.AccrualInput
import com.daraza.app.domain.finance.AdjustmentEvent
import com.daraza.app.domain.finance.InterestAccrualEngine
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.RepaymentEvent
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.finance.Fx.balance
import com.daraza.app.finance.Fx.config
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeCaseTest {

    private fun accrue(
        asOf: String, events: List<com.daraza.app.domain.finance.LoanEvent> = emptyList(), principal: Long = rs(10_000), lending: String = "2027-01-01",
        configs: List<com.daraza.app.domain.model.InterestConfiguration> = listOf(config("4", lending)),
    ) = InterestAccrualEngine.accrue(AccrualInput(d(lending), principal, LoanType.OPEN_ENDED, null, configs, events, d(asOf)))

    // ---- zero / tiny / huge
    @Test fun `zero interest rate accrues nothing even when compounding`() {
        assertEquals(0L, balance(rs(10_000), "2027-01-01", "2028-01-01", "0").totalInterest.amountInPaise)
        assertEquals(0L, balance(rs(10_000), "2027-01-01", "2030-01-01", "0", comp = CompoundingFrequency.MONTHLY).totalInterest.amountInPaise)
    }

    @Test fun `a very small rate on a large principal is exact`() =
        assertEquals(12_000L, balance(rs(1_00_00_000), "2027-01-01", "2028-01-01", "0.0001").totalInterest.amountInPaise) // 0.0001% a month on ₹1 crore

    @Test fun `a very small rate on a small principal rounds down to zero`() =
        assertEquals(0L, balance(rs(100), "2027-01-01", "2028-01-01", "0.000001").totalInterest.amountInPaise)

    @Test fun `very large principal one thousand crore`() {
        val b = balance(10_000_000_000_000L, "2027-01-01", "2027-02-01", "2")
        assertEquals(200_000_000_000L, b.totalInterest.amountInPaise)
        assertEquals(10_200_000_000_000L, b.totalOutstanding.amountInPaise)
    }

    @Test fun `largest supported principal`() {
        val b = balance(1_000_000_000_000_000L, "2027-01-01", "2028-01-01", "1", InterestRatePeriod.YEARLY)
        assertEquals(10_000_000_000_000L, b.totalInterest.amountInPaise)
    }

    @Test fun `arithmetic overflow is reported as a domain error never wrapped`() {
        val r = accrue("2029-01-01", principal = Long.MAX_VALUE / 2, configs = listOf(config("100", "2027-01-01", InterestRatePeriod.YEARLY)))
        val cfg = config("100", "2027-01-01", InterestRatePeriod.YEARLY)
        val loan = Fx.loan(Long.MAX_VALUE / 2, "2027-01-01")
        val result = LoanBalanceCalculator.calculate(Fx.snapshot(loan, cfg), d("2029-01-01"))
        assertTrue(r is DomainResult.Success) // the engine itself fits in a Long
        assertEquals(DomainError.FinancialOverflow, (result as DomainResult.Failure).error) // but principal + interest does not
    }

    // ---- rounding boundaries: HALF_UP on exact ties
    @Test fun `exactly half a paise rounds up`() {
        assertEquals(1L, balance(50, "2027-01-01", "2027-02-01", "1").totalInterest.amountInPaise)    // 0.5
        assertEquals(2L, balance(150, "2027-01-01", "2027-02-01", "1").totalInterest.amountInPaise)   // 1.5
        assertEquals(1L, balance(1, "2027-01-01", "2028-01-01", "50", InterestRatePeriod.YEARLY).totalInterest.amountInPaise) // 0.5
    }

    @Test fun `just under half a paise rounds down`() =
        assertEquals(0L, balance(49, "2027-01-01", "2027-02-01", "1").totalInterest.amountInPaise) // 0.49

    @Test fun `a tenth of a paise rounds to zero`() =
        assertEquals(0L, balance(1, "2027-01-01", "2027-01-11", "1", InterestRatePeriod.DAILY).let { it.totalInterest.amountInPaise }) // 1 x 0.01 x 10 = 0.1

    // ---- invalid / inconsistent input
    @Test fun `calculation before the lending date`() =
        assertTrue(accrue("2026-12-31").errorOrNull() is DomainError.DateBeforeLendingDate)

    @Test fun `an event before the lending date`() {
        val e = accrue("2027-03-01", listOf(RepaymentEvent("r", d("2026-12-01"), 0, 100)))
        assertTrue(e.errorOrNull() is DomainError.DateBeforeLendingDate)
    }

    @Test fun `events out of chronological order`() {
        val e = accrue("2027-03-01", listOf(RepaymentEvent("a", d("2027-02-01"), 0, 100), RepaymentEvent("b", d("2027-01-15"), 0, 100)))
        assertTrue(e.errorOrNull() is DomainError.InconsistentHistory)
    }

    @Test fun `duplicate transaction ids are rejected`() {
        val e = accrue("2027-03-01", listOf(RepaymentEvent("same", d("2027-02-01"), 0, 100), RepaymentEvent("same", d("2027-02-02"), 0, 100)))
        assertEquals(DomainError.DuplicateTransaction("same"), e.errorOrNull())
    }

    @Test fun `negative allocations are inconsistent`() =
        assertTrue(accrue("2027-03-01", listOf(RepaymentEvent("a", d("2027-02-01"), -1, 100))).errorOrNull() is DomainError.InconsistentHistory)

    @Test fun `waiving more interest than owed is inconsistent`() =
        assertTrue(accrue("2027-03-01", listOf(AdjustmentEvent("a", d("2027-02-01"), -40_001))).errorOrNull() is DomainError.InconsistentHistory)

    @Test fun `principal repayment above the outstanding principal is inconsistent`() =
        assertTrue(accrue("2027-03-01", listOf(RepaymentEvent("a", d("2027-02-01"), 0, rs(10_001)))).errorOrNull() is DomainError.InconsistentHistory)

    @Test fun `more than a hundred years is out of range`() =
        assertTrue(accrue("2128-01-01").errorOrNull() is DomainError.DateOutOfRange)

    @Test fun `the first configuration must start on the lending date`() =
        assertTrue(accrue("2027-03-01", configs = listOf(config("4", "2027-01-01", effective = "2027-01-02"))).errorOrNull() is DomainError.InvalidInterestConfiguration)

    @Test fun `compounding cannot change mid loan`() {
        val configs = listOf(config("4", "2027-01-01"), config("4", "2027-01-01", comp = CompoundingFrequency.MONTHLY, id = "cfg-2", effective = "2027-02-01"))
        assertTrue(accrue("2027-03-01", configs = configs).errorOrNull() is DomainError.InvalidInterestConfiguration)
    }

    @Test fun `configurations must have strictly increasing effective dates`() {
        val configs = listOf(config("4", "2027-01-01"), config("5", "2027-01-01", id = "cfg-2", effective = "2027-02-01"), config("6", "2027-01-01", id = "cfg-3", effective = "2027-02-01"))
        assertTrue(accrue("2027-03-01", configs = configs).errorOrNull() is DomainError.InvalidInterestConfiguration)
    }

    @Test fun `events after the as of date are ignored`() {
        val b = accrue("2027-02-01", listOf(RepaymentEvent("late", d("2027-06-01"), 0, 100))).getOrThrow()
        assertEquals(rs(10_000), b.outstandingPrincipal)
        assertTrue(b.eventResults.isEmpty())
    }

    // ---- rate changes: never retroactive
    @Test fun `a rate change applies only from its effective date`() {
        val configs = listOf(config("4", "2027-01-01"), config("6", "2027-01-01", id = "cfg-2", effective = "2027-03-01"))
        assertEquals(80_000L, accrue("2027-03-01", configs = configs).getOrThrow().accruedInterest)  // 2 months at 4%
        assertEquals(200_000L, accrue("2027-05-01", configs = configs).getOrThrow().accruedInterest) // + 2 months at 6%
    }

    @Test fun `a mid month rate change prorates both sides`() {
        val configs = listOf(config("4", "2027-01-01"), config("6", "2027-01-01", id = "cfg-2", effective = "2027-01-16"))
        assertEquals(50_000L, accrue("2027-02-01", configs = configs).getOrThrow().accruedInterest) // 15 days at 4% + 15 days at 6%
    }

    @Test fun `rate change inside a compounding period splits that period`() {
        val c1 = config("3", "2027-01-01", comp = CompoundingFrequency.MONTHLY)
        val c2 = config("6", "2027-01-01", comp = CompoundingFrequency.MONTHLY, id = "cfg-2", effective = "2027-02-16")
        val r = accrue("2027-03-01", configs = listOf(c1, c2)).getOrThrow()
        // Jan: full period 3% = 30,000. 1-16 Feb: 15 days at 3% on 1,030,000 = 15,450; 16 Feb-1 Mar: 15 days at 6% on 1,030,000 = 30,900.
        assertEquals(30_000L + 15_450L + 30_900L, r.capitalizedInterest)
        assertEquals(0L, r.accruedInterest)
    }

    @Test fun `the rate change does not alter interest already accrued before it`() {
        val before = accrue("2027-03-01", configs = listOf(config("4", "2027-01-01"))).getOrThrow().accruedInterest
        val withChange = accrue("2027-03-01", configs = listOf(config("4", "2027-01-01"), config("9", "2027-01-01", id = "cfg-2", effective = "2027-03-01"))).getOrThrow().accruedInterest
        assertEquals(before, withChange)
    }

    @Test fun `a rate change may switch the rate period`() {
        val weekly = com.daraza.app.domain.model.DayCountConvention.THIRTY_360 // a rate change must keep the day-count convention
        val configs = listOf(config("4", "2027-01-01"), config("1", "2027-01-01", InterestRatePeriod.WEEKLY, conv = weekly, id = "cfg-2", effective = "2027-02-01"))
        // Jan: 4% a month = 40,000. Then 1% a week for 14 days = 2% = 20,000.
        val r = accrue("2027-02-15", configs = configs).getOrThrow()
        assertEquals(40_000L + 20_000L, r.accruedInterest)
    }

    // ---- adjustments inside the engine
    @Test fun `positive and negative adjustments change the interest owed and are tracked`() {
        val r = accrue("2027-02-01", listOf(AdjustmentEvent("a", d("2027-02-01"), -15_000), AdjustmentEvent("b", d("2027-02-01"), 5_000))).getOrThrow()
        assertEquals(30_000L, r.accruedInterest)  // 40,000 - 15,000 + 5,000
        assertEquals(-10_000L, r.interestAdjusted)
    }

    @Test fun `event results expose interest generated since the previous event for the ledger`() {
        val r = accrue("2027-03-01", listOf(
            RepaymentEvent("r1", d("2027-02-01"), 40_000, rs(1_000)),  // 400 interest + 1,000 principal -> 9,000 left
            RepaymentEvent("r2", d("2027-03-01"), 36_000, 0),          // a month later: 4% of 9,000 = 360
        )).getOrThrow()
        assertEquals(40_000L, r.eventResults[0].interestGenerated)
        assertEquals(40_000L, r.eventResults[0].interestDueBefore)
        assertEquals(rs(10_000), r.eventResults[0].principalBefore)
        assertEquals(rs(9_000), r.eventResults[0].principalAfter)
        assertEquals(36_000L, r.eventResults[1].interestGenerated)
        assertEquals(0L, r.eventResults[1].interestAfter)
    }
}
