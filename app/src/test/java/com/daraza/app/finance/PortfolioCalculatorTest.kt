package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.finance.LoanEstimator
import com.daraza.app.domain.finance.EstimateHorizon
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.BorrowerListQuery
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.PortfolioSummary
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dashboard and borrower-list numbers. Every figure is a sum of Stage 2 engine balances, asserted to the paisa. */
class PortfolioCalculatorTest {

    private fun borrower(id: String, name: String, phone: String? = null, archived: Boolean = false, seq: Long = 0) =
        Borrower(id, name, phone, null, null, null, Fx.T0.plusSeconds(seq), Fx.T0.plusSeconds(seq), archived)

    private fun snap(loanId: String, borrowerId: String, principalRupees: Long, rate: String = "4", type: LoanType = LoanType.OPEN_ENDED,
                     maturity: String? = null, status: LoanStatus = LoanStatus.ACTIVE, repayments: List<com.daraza.app.domain.model.Repayment> = emptyList(),
                     lending: String = "2027-01-01") =
        Fx.snapshot(
            Fx.loan(rs(principalRupees), lending, type, maturity, status, id = loanId).copy(borrowerId = borrowerId),
            Fx.config(rate, lending), repayments = repayments.map { it.copy(loanId = loanId) },
        )

    // ---- the standard portfolio: Asha (2 open loans, one overdue), Bilal (1 settled, 1 cancelled, 1 draft)
    private val asha = borrower("asha", "Asha", "+91 98765 43210", seq = 1)
    private val bilal = borrower("bilal", "Bilal", null, seq = 2)
    private val asOf = d("2027-04-01")
    private val loans = listOf(
        snap("l1", "asha", 10_000, "4"),                                                           // open-ended: 3 months x 4%
        snap("l2", "asha", 5_000, "2", LoanType.FIXED_TERM, "2027-03-01"),                         // matured 1 Mar -> OVERDUE
        snap("l3", "bilal", 3_000, "2", repayments = listOf(Fx.repayment("r1", "2027-02-01", interestPaise = 6_000, principalPaise = rs(3_000)))), // settled 1 Feb
        snap("l4", "bilal", 9_999, "4", status = LoanStatus.CANCELLED),
        snap("l5", "bilal", 8_888, "4", status = LoanStatus.DRAFT),
    )
    private val view = PortfolioCalculator.compute(listOf(asha, bilal), loans, asOf)

    @Test fun `dashboard totals sum the engine balances of open loans only`() {
        val s = view.summary
        assertEquals(1_120_000L + 530_000L, s.totalOutstanding.amountInPaise)           // 11,200.00 + 5,300.00
        assertEquals(rs(10_000) + rs(5_000), s.principalOutstanding.amountInPaise)
        assertEquals(120_000L + 30_000L, s.interestOwed.amountInPaise)                  // 1,200 + 300
        assertEquals(s.totalOutstanding, s.principalOutstanding + s.interestOwed)
    }

    @Test fun `open overdue and settled counts`() {
        assertEquals(2, view.summary.openLoans)
        assertEquals(1, view.summary.overdueLoans)
        assertEquals(1, view.summary.settledLoans)
    }

    @Test fun `settled cancelled and draft loans never add to outstanding`() {
        val byId = view.loans.associateBy { it.loan.id }
        assertEquals(LoanStatus.SETTLED, byId.getValue("l3").status)
        assertEquals(0L, byId.getValue("l3").balance!!.totalOutstanding.amountInPaise)
        assertEquals(1_650_000L, view.summary.totalOutstanding.amountInPaise) // would be far larger if l4/l5 leaked in
    }

    @Test fun `total lent excludes cancelled and draft and repayments received counts settled loans`() {
        assertEquals(rs(10_000) + rs(5_000) + rs(3_000), view.summary.totalLent.amountInPaise)
        assertEquals(rs(3_000) + 6_000L, view.summary.totalRepaymentsReceived.amountInPaise)
        assertTrue(view.summary.hasAnyLoans)
    }

    @Test fun `settlement date is the date of the settling repayment`() =
        assertEquals(d("2027-02-01"), view.loans.first { it.loan.id == "l3" }.settledOn)

    @Test fun `a borrower can have many loans and the summaries add up`() {
        val a = view.borrowers.first { it.borrower.id == "asha" }
        assertEquals(2, a.loans.size)
        assertEquals(2, a.openLoanCount)
        assertTrue(a.hasOverdue)
        assertEquals(1_650_000L, a.totalOutstanding.amountInPaise)
        assertEquals(rs(15_000), a.totalLent.amountInPaise)
        val b = view.borrowers.first { it.borrower.id == "bilal" }
        assertEquals(0, b.openLoanCount); assertEquals(1, b.settledLoanCount)
        assertEquals(0L, b.totalOutstanding.amountInPaise)
        assertEquals(rs(3_000), b.totalLent.amountInPaise)          // cancelled + draft excluded
        assertEquals(rs(3_000) + 6_000L, b.totalRepaid.amountInPaise)
        assertFalse(b.hasOverdue)
    }

    @Test fun `an empty portfolio is empty not fake`() {
        val v = PortfolioCalculator.compute(emptyList(), emptyList(), asOf)
        assertEquals(PortfolioSummary.Empty, v.summary)
        assertFalse(v.summary.hasAnyLoans)
        val onlyBorrowers = PortfolioCalculator.compute(listOf(asha), emptyList(), asOf)
        assertEquals(0, onlyBorrowers.borrowers.single().loans.size)
        assertEquals(0L, onlyBorrowers.borrowers.single().totalOutstanding.amountInPaise)
    }

    @Test fun `a loan dated after today is valued on its lending date with nothing accrued`() {
        val future = PortfolioCalculator.summarizeLoan(snap("lf", "asha", 1_000, lending = "2027-06-01"), "Asha", asOf)
        assertEquals(rs(1_000), future.balance!!.totalOutstanding.amountInPaise)
        assertEquals(0L, future.balance!!.totalInterest.amountInPaise)
    }

    @Test fun `a loan whose history cannot be valued is flagged not hidden or invented`() {
        val bad = snap("lb", "asha", 1_000, repayments = listOf(Fx.repayment("rb", "2027-02-01", interestPaise = 999_999, principalPaise = 0)))
        val s = PortfolioCalculator.summarizeLoan(bad, "Asha", asOf)
        assertNull(s.balance)
        assertTrue(s.error is DomainError.InconsistentHistory)
        assertEquals(0L, s.outstanding.amountInPaise)
        PortfolioCalculator.summarize(listOf(s)) // must not throw
    }

    @Test fun `loan detail view reports live balance configuration and elapsed days`() {
        val cfg1 = Fx.config("4", "2027-01-01")
        val cfg2 = Fx.config("6", "2027-01-01", id = "cfg-2", effective = "2027-03-01")
        val s = Fx.snapshot(Fx.loan(rs(10_000), "2027-01-01").copy(borrowerId = "asha"), cfg1, cfg2)
        val detail = PortfolioCalculator.loanDetail(s, asha, asOf)
        assertEquals(2, detail.configurations.size)
        assertEquals(java.math.BigDecimal("6"), detail.currentConfiguration.rate)             // rate in force on 1 Apr
        assertEquals(90, detail.daysElapsed)
        assertEquals(80_000L + 60_000L, detail.balance!!.totalInterest.amountInPaise)          // 2 months at 4% + 1 month at 6%
        assertFalse(detail.hasFinancialHistory)
        assertTrue(detail.canRecordRepayment)
        val earlier = PortfolioCalculator.loanDetail(s, asha, d("2027-02-01"))
        assertEquals(java.math.BigDecimal("4"), earlier.currentConfiguration.rate)
        val withRepayment = PortfolioCalculator.loanDetail(Fx.snapshot(Fx.loan(rs(10_000), "2027-01-01"), cfg1, repayments = listOf(Fx.repayment("r", "2027-02-01", 40_000, 10_000))), asha, asOf)
        assertTrue(withRepayment.hasFinancialHistory)
    }

    @Test fun `settled loans cannot record repayments`() {
        val settled = PortfolioCalculator.loanDetail(loans[2], bilal, asOf)
        assertEquals(LoanStatus.SETTLED, settled.status)
        assertFalse(settled.canRecordRepayment)
        assertFalse(settled.canEdit)
    }

    // ================= search / filter / sort
    private val people = listOf(
        borrower("1", "Rahul Sharma", "+91 98765 43210", seq = 1),
        borrower("2", "rahul verma", "09 12345 67890", seq = 2),
        borrower("3", "Rahul Sharma", null, seq = 3),             // identical name, different person
        borrower("4", "Zoya", "99999 11111", seq = 4),
        borrower("5", "Old Customer", null, archived = true, seq = 5),
    )
    private val peopleLoans = listOf(
        snap("a", "1", 1_000, "4"),                                   // open-ended, active
        snap("b", "2", 1_000, "4", LoanType.FIXED_TERM, "2027-02-01"), // overdue by 1 Apr
        snap("c", "4", 2_000, "4", repayments = listOf(Fx.repayment("rc", "2027-02-01", 8_000, rs(2_000)))), // settled
        snap("d", "4", 3_000, "4", LoanType.FIXED_TERM, "2027-12-31"),  // active fixed-term
    )
    private val peopleView = PortfolioCalculator.compute(people, peopleLoans, asOf)
    private fun names(q: BorrowerListQuery) = PortfolioCalculator.filterBorrowers(peopleView.borrowers, q).map { it.borrower.id }

    @Test fun `search by name ignores case and matches substrings`() {
        assertEquals(listOf("1", "3", "2"), names(BorrowerListQuery(search = "rahul")))   // name order, then creation order
        assertEquals(listOf("4"), names(BorrowerListQuery(search = "OYA")))
        assertEquals(emptyList<String>(), names(BorrowerListQuery(search = "nobody")))
    }

    @Test fun `search by phone uses digits only`() {
        assertEquals(listOf("1"), names(BorrowerListQuery(search = "98765")))
        assertEquals(listOf("1"), names(BorrowerListQuery(search = "+91 98765")))
        assertEquals(listOf("2"), names(BorrowerListQuery(search = "12345 678")))
        assertEquals(listOf("4"), names(BorrowerListQuery(search = "99999")))
    }

    @Test fun `blank search shows everyone active`() = assertEquals(listOf("1", "3", "2", "4"), names(BorrowerListQuery(search = "   ")))

    @Test fun `identical names stay distinct people`() {
        val rahuls = PortfolioCalculator.filterBorrowers(peopleView.borrowers, BorrowerListQuery(search = "Rahul Sharma"))
        assertEquals(2, rahuls.size)
        assertEquals(setOf("1", "3"), rahuls.map { it.borrower.id }.toSet())
    }

    @Test fun `archived and active borrowers are separate lists`() {
        assertEquals(listOf("5"), names(BorrowerListQuery(showArchived = true)))
        assertFalse(names(BorrowerListQuery()).contains("5"))
    }

    @Test fun `loan filters keep borrowers with any matching loan`() {
        assertEquals(listOf("1", "2", "4"), names(BorrowerListQuery(loanFilter = LoanFilter.ACTIVE)).sorted()) // 1 open-ended, 2 overdue (still owed), 4 active fixed-term
        assertEquals(listOf("2"), names(BorrowerListQuery(loanFilter = LoanFilter.OVERDUE)))
        assertEquals(listOf("4"), names(BorrowerListQuery(loanFilter = LoanFilter.SETTLED)))
        assertEquals(listOf("1", "4"), names(BorrowerListQuery(loanFilter = LoanFilter.OPEN_ENDED)).sorted()) // 4 has a settled open-ended loan
        assertEquals(listOf("2", "4"), names(BorrowerListQuery(loanFilter = LoanFilter.FIXED_TERM)))
    }

    @Test fun `active filter includes overdue loans because they are still owed`() =
        assertTrue(names(BorrowerListQuery(loanFilter = LoanFilter.ACTIVE)).contains("2"))

    @Test fun `search and filter combine`() =
        assertEquals(listOf("2"), names(BorrowerListQuery(search = "rahul", loanFilter = LoanFilter.OVERDUE)))

    @Test fun `sort alphabetically is case insensitive`() =
        assertEquals(listOf("1", "3", "2", "4"), names(BorrowerListQuery(sort = BorrowerSort.NAME)))

    @Test fun `sort by outstanding puts the largest balance first`() {
        val order = names(BorrowerListQuery(sort = BorrowerSort.OUTSTANDING))
        assertEquals("4", order.first())                        // 3,000 + 3 months' interest: the largest
        assertEquals(listOf("4", "1", "2", "3"), order)         // 1 and 2 tie at 1,120.00, so the name decides; 3 owes nothing
        val sums = PortfolioCalculator.filterBorrowers(peopleView.borrowers, BorrowerListQuery(sort = BorrowerSort.OUTSTANDING)).map { it.totalOutstanding.amountInPaise }
        assertEquals(sums.sortedDescending(), sums)
    }

    // ================= estimator
    private val amit = Fx.config("4", "2027-01-01")

    @Test fun `fixed term estimate runs the real engine to maturity`() {
        val p = LoanEstimator.estimate(Money(rs(30_000)), d("2027-01-01"), LoanType.FIXED_TERM, d("2027-04-01"), amit).getOrThrow().single()
        assertEquals(EstimateHorizon.AT_MATURITY, p.horizon)
        assertEquals(360_000L, p.interest.amountInPaise)
        assertEquals(rs(30_000) + 360_000L, p.totalOutstanding.amountInPaise)
    }

    @Test fun `open ended estimate shows one month three months and a year`() {
        val rahul = Fx.config("2", "2027-01-01")
        val pts = LoanEstimator.estimate(Money(rs(10_000)), d("2027-01-01"), LoanType.OPEN_ENDED, null, rahul).getOrThrow()
        assertEquals(listOf(EstimateHorizon.AFTER_1_MONTH, EstimateHorizon.AFTER_3_MONTHS, EstimateHorizon.AFTER_1_YEAR), pts.map { it.horizon })
        assertEquals(listOf(20_000L, 60_000L, 240_000L), pts.map { it.interest.amountInPaise })
    }

    @Test fun `compound estimate matches the compounding engine`() {
        val c = Fx.config("3", "2027-01-01", comp = CompoundingFrequency.MONTHLY)
        val pts = LoanEstimator.estimate(Money(rs(10_000)), d("2027-01-01"), LoanType.OPEN_ENDED, null, c).getOrThrow()
        assertEquals(30_000L, pts[0].interest.amountInPaise)
        assertEquals(92_727L, pts[1].interest.amountInPaise)
        assertNotNull(pts[2])
        assertEquals(425_761L, pts[2].interest.amountInPaise)   // 1.03^12 - 1 on 10,000 = 4,257.61
    }
}
