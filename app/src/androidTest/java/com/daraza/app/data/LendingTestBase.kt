package com.daraza.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before

/** Ids "id-1", "id-2", ... with optional forced overrides (to provoke duplicate-id failures deterministically). */
class ScriptedIds(private val overrides: MutableMap<Int, String> = mutableMapOf()) : IdGenerator {
    private var n = 0
    fun force(callNumber: Int, id: String) { overrides[callNumber] = id }
    val calls: Int get() = n
    override fun newId(): String { n++; return overrides[n] ?: "id-$n" }
}

/**
 * Real Room + real SQLite on the device, in memory. "Today" is fixed at 31 Dec 2027 in India, so
 * repayment dates in 2027 are valid and dates in 2028 are "in the future".
 */
abstract class LendingTestBase {
    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val today: LocalDate = LocalDate.parse("2027-12-31")
    protected val clock: Clock = Clock.fixed(Instant.parse("2027-12-31T06:30:00Z"), ZoneId.of("Asia/Kolkata"))
    protected val ids = ScriptedIds()
    protected lateinit var db: DarazaDatabase
    protected lateinit var repos: RoomLendingRepositories

    @Before open fun setUp() {
        db = DarazaDatabase.configure(Room.inMemoryDatabaseBuilder(context, DarazaDatabase::class.java)).allowMainThreadQueries().build()
        repos = RoomLendingRepositories(db, clock, ids)
    }

    @After open fun tearDown() { db.close() }

    protected fun d(iso: String): LocalDate = LocalDate.parse(iso)
    protected fun rs(rupees: Long) = rupees * 100

    protected fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    protected fun borrower(name: String = "Rahul"): Borrower = run { repos.borrowers.createBorrower(NewBorrower(name)).getOrThrow() }

    protected fun config(
        rate: String = "4", lending: String = "2027-01-01", period: InterestRatePeriod = InterestRatePeriod.MONTHLY,
        comp: CompoundingFrequency = CompoundingFrequency.NONE, allocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
        overdue: String? = null, id: String = "",
    ) = InterestConfiguration(
        id = id,
        calculationType = if (comp == CompoundingFrequency.NONE) InterestCalculationType.SIMPLE else InterestCalculationType.COMPOUND,
        rate = BigDecimal(rate), ratePeriod = period, compoundingFrequency = comp, repaymentAllocation = allocation,
        overdueRateEnabled = overdue != null, overdueRate = overdue?.let { BigDecimal(it) },
        effectiveDate = d(lending), createdAt = clock.instant(),
    )

    /** Creates a borrower, an interest configuration starting on the lending date, and the loan. */
    protected fun loan(
        principalRupees: Long = 10_000, lending: String = "2027-01-01", rate: String = "4",
        type: LoanType = LoanType.OPEN_ENDED, maturity: String? = null, comp: CompoundingFrequency = CompoundingFrequency.NONE,
        allocation: RepaymentAllocation = RepaymentAllocation.INTEREST_FIRST, overdue: String? = null, borrowerId: String? = null,
    ): Loan = run {
        val b = borrowerId ?: borrower().id
        val c = repos.interest.createConfiguration(config(rate, lending, comp = comp, allocation = allocation, overdue = overdue)).getOrThrow()
        repos.loans.createLoan(NewLoan(b, Money(rs(principalRupees)), d(lending), type, maturity?.let(::d), c.id)).getOrThrow()
    }

    protected fun repay(loanId: String, rupees: Long, date: String, method: PaymentMethod = PaymentMethod.UPI) =
        run { repos.repayments.recordRepayment(NewRepayment(loanId, Money(rs(rupees)), d(date), method)) }

    protected fun repayPaise(loanId: String, paise: Long, date: String) =
        run { repos.repayments.recordRepayment(NewRepayment(loanId, Money(paise), d(date))) }

    protected fun balance(loanId: String, asOf: String) = run { repos.loans.getLoanBalance(loanId, d(asOf)).getOrThrow() }

    protected fun count(table: String): Long =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }

    protected fun assertError(expected: Class<out DomainError>, result: DomainResult<*>) {
        val e = result.errorOrNull()
        assertTrue("expected ${expected.simpleName} but was $e", e != null && expected.isInstance(e))
    }
}
