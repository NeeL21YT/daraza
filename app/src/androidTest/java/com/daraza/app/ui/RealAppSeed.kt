package com.daraza.app.ui

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.daraza.app.DarazaApplication
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.repository.NewLoanRequest
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in (`-e seed true`): writes a small, clearly test-named ledger into the REAL app database through the app's own repositories,
 * so a human can kill and relaunch the app and confirm that data survives a restart. Never runs in the normal suite.
 */
class RealAppSeed {
    @Test fun seed() { runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("seed") == "true")
        val c = (ApplicationProvider.getApplicationContext<DarazaApplication>()).container
        val today = LocalDate.now(c.clock)
        val b = c.borrowerRepository.createBorrower(NewBorrower("Restart Test Borrower", phoneNumber = "90000 12345")).getOrThrow()
        val cfg = InterestConfiguration("", InterestCalculationType.SIMPLE, BigDecimal("2"), InterestRatePeriod.MONTHLY, effectiveDate = today.minusMonths(2), createdAt = c.clock.instant())
        val loan = c.loanRepository.createLoanWithConfiguration(
            NewLoanRequest(UUID.randomUUID().toString(), b.id, Money(2_500_000), today.minusMonths(2), LoanType.OPEN_ENDED, null, cfg),
        ).getOrThrow()
        c.repaymentRepository.recordRepayment(NewRepayment(loan.id, Money(500_000), today.minusMonths(1))).getOrThrow()
    } }
}
