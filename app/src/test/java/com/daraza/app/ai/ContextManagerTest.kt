package com.daraza.app.ai

import com.daraza.app.ai.action.ConfirmationCard
import com.daraza.app.ai.action.ContextManager
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EntityResolver
import com.daraza.app.ai.action.PendingTurnOutcome
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextManagerTest {
    private fun seededLedger(): FakeLedger = FakeLedger().apply {
        borrower("b1", "Rahul Sharma")
        borrower("b2", "Laxmi")
        loan("l1", "b1", rupees = 10_000, lending = "2027-01-01")
        loan("l2", "b2", rupees = 5_000, lending = "2027-02-01")
    }

    private fun samplePendingCreateLoan(): CreateLoanAction = CreateLoanAction(
        id = "p1",
        borrowerId = null,
        borrowerName = "Sakshi",
        newBorrowerName = "Sakshi",
        principalPaise = 500_000L,
        rate = "2",
        ratePeriod = InterestRatePeriod.MONTHLY,
        customPeriodDays = null,
        calculationType = InterestCalculationType.SIMPLE,
        compounding = CompoundingFrequency.NONE,
        loanType = LoanType.OPEN_ENDED,
        lendingDate = "2027-03-01",
        maturityDate = null,
        card = ConfirmationCard("Create loan?", emptyList()),
    )

    @Test fun `modifies unconfirmed pending loan terms without mutating another borrower`() = runBlocking {
        val ledger = seededLedger()
        val resolver = EntityResolver(ledger)
        val context = ContextManager(ledger, resolver)
        val pending = samplePendingCreateLoan()

        val rateChange = context.handlePendingProposalTurn(
            Interpretation(IntentType.EDIT_LOAN, Entities(rate = "3")),
            "Make it 3% instead",
            emptyList(),
            pending,
            hi = false,
        )
        assertTrue(rateChange is PendingTurnOutcome.DispatchCreateLoan)
        val updated = (rateChange as PendingTurnOutcome.DispatchCreateLoan).interpretation
        assertEquals("3", updated.entities.rate)
        assertEquals(InterestRatePeriod.MONTHLY, updated.entities.ratePeriod)
        assertEquals(500_000L, updated.entities.principalPaise)

        // Mentioning an existing different borrower escapes the pending proposal safely.
        val switchedBorrower = context.handlePendingProposalTurn(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Laxmi")),
            "How much does Laxmi owe?",
            emptyList(),
            pending,
            hi = false,
        )
        assertNull(switchedBorrower)
    }

    @Test fun `updates pending repayment date and principal basis cleanly`() = runBlocking {
        val ledger = seededLedger()
        val context = ContextManager(ledger, EntityResolver(ledger))
        val pendingRepay = RecordRepaymentAction(
            id = "r1",
            loanId = "l2",
            borrowerName = "Laxmi",
            amountPaise = 200_000L,
            date = "2027-03-01",
            card = ConfirmationCard("Record repayment?", emptyList()),
            principalBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL,
        )

        val dateEdit = context.handlePendingProposalTurn(
            Interpretation(IntentType.EDIT_LOAN),
            "Change the date to yesterday",
            emptyList(),
            pendingRepay,
            hi = false,
        )
        assertTrue(dateEdit is PendingTurnOutcome.DispatchRecordRepayment)
        val dispatch = (dateEdit as PendingTurnOutcome.DispatchRecordRepayment).interpretation
        assertEquals("2027-02-28", dispatch.entities.date)
        assertEquals(200_000L, dispatch.entities.amountPaise)
    }

    @Test fun `drops hallucinated stale borrower names on standalone and portfolio queries`() = runBlocking {
        val ledger = seededLedger()
        val context = ContextManager(ledger, EntityResolver(ledger))

        val portfolioTurn = context.dropInventedName(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Laxmi")),
            "What about from all borrowers?",
            listOf("How much interest from Laxmi?"),
        )
        assertNull(portfolioTurn.entities.borrowerName)

        val standaloneInvented = context.dropInventedName(
            Interpretation(IntentType.CREATE_LOAN, Entities(borrowerName = "Gemma")),
            "I lent someone 500",
            emptyList(),
        )
        assertNull(standaloneInvented.entities.borrowerName)
    }

    @Test fun `carries pronoun and topic only for valid follow-up queries`() = runBlocking {
        val ledger = seededLedger()
        val context = ContextManager(ledger, EntityResolver(ledger))

        val (_, pronounCtx) = context.buildContext(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Laxmi")),
            "What about her interest till June?",
            "How much does Laxmi owe?",
            listOf("How much does Laxmi owe?"),
            fromChoice = false,
        )
        assertTrue(pronounCtx.followUp)
        assertEquals("How much does Laxmi owe?", pronounCtx.topicPriorUserText)

        // Switching away from interest cleanly stops interest topic carryover.
        val (_, nonInterestCtx) = context.buildContext(
            Interpretation(IntentType.GET_TOTAL_LENT),
            "What is my total lent principal?",
            "How much interest did Laxmi pay?",
            listOf("How much interest did Laxmi pay?"),
            fromChoice = false,
        )
        assertFalse(nonInterestCtx.carriedInterest)
    }

    @Test fun `prevents future promise from triggering repayment continuation and blocks hallucinated fixed term`() = runBlocking {
        val ledger = seededLedger()
        val context = ContextManager(ledger, EntityResolver(ledger))

        assertFalse(
            ContextManager.isContinuingRepaymentConversation(
                "Woh kal lauta dega",
                listOf("Some regular summary"),
            ),
        )

        val merged = context.mergeCreateLoanContext(
            Interpretation(
                IntentType.CREATE_LOAN,
                Entities(
                    borrowerName = "Munch",
                    principalPaise = 200_000L,
                    rate = "5",
                    ratePeriod = InterestRatePeriod.MONTHLY,
                    loanType = LoanType.FIXED_TERM,
                ),
            ),
            "Munch took 2000 rupees from me at 5% per month",
            emptyList(),
        )
        // Small model invented FIXED_TERM with no date in text; ContextManager resets it to null so Daraza clarifies.
        assertNull(merged.entities.loanType)
        assertNull(merged.entities.maturityDate)
    }

    @Test fun `answers future projection question on unconfirmed pending loan read-only`() = runBlocking {
        val ledger = seededLedger()
        val context = ContextManager(ledger, EntityResolver(ledger))
        val outcome = context.handlePendingProposalTurn(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE),
            "How much will this loan owe on 1 June 2027?",
            emptyList(),
            samplePendingCreateLoan(),
            hi = false,
        )
        assertTrue(outcome is PendingTurnOutcome.Resolved)
        val reply = (outcome as PendingTurnOutcome.Resolved).understanding as Understanding.Reply
        assertTrue(reply.text.contains("Confirm", ignoreCase = true))
        assertTrue(reply.text.contains("Sakshi"))
    }
}

