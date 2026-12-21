package com.daraza.app.ai

import com.daraza.app.ai.action.EntityResolver
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntityResolverTest {
    private fun seededLedger(): FakeLedger = FakeLedger().apply {
        borrower("b1", "Rahul Sharma", phone = "9876543210")
        borrower("b2", "Rahul Verma", phone = "9123456789")
        borrower("b3", "Laxmi", phone = "9988776655")
        borrower("b4", "Pooja Devi")
        borrower("b5", "Ram Kumar")
        borrower("b6", "Old Borrower", archived = true)
        loan("l1", "b3", rupees = 5_000, lending = "2027-01-01")
        loan("l2", "b3", rupees = 2_000, lending = "2027-02-01")
        loan("l3", "b1", rupees = 10_000, lending = "2027-01-15")
    }

    @Test fun `resolves exact match and unambiguous partial match`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val exact = resolver.resolveBorrower(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Laxmi")),
            mutating = false,
            allowNew = false,
            hi = false,
        )
        assertTrue(exact is EntityResolver.BorrowerResolution.Existing)
        assertEquals("b3", (exact as EntityResolver.BorrowerResolution.Existing).summary.borrower.id)

        val partial = resolver.resolveBorrower(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Sharma")),
            mutating = false,
            allowNew = false,
            hi = false,
        )
        assertTrue(partial is EntityResolver.BorrowerResolution.Existing)
        assertEquals("b1", (partial as EntityResolver.BorrowerResolution.Existing).summary.borrower.id)
    }

    @Test fun `asks for clarification when multiple borrowers share first name`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val dup = resolver.resolveBorrower(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Rahul")),
            mutating = false,
            allowNew = false,
            hi = false,
        )
        assertTrue(dup is EntityResolver.BorrowerResolution.Stop)
        val clarify = (dup as EntityResolver.BorrowerResolution.Stop).understanding as Understanding.Clarify
        assertEquals(2, clarify.choices.size)
        assertEquals(setOf("b1", "b2"), clarify.choices.mapNotNull { it.interpretation.resolvedBorrowerId }.toSet())
    }

    @Test fun `asks did you mean for fuzzy misspellings like Lakshmi and Puja`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val laxmi = resolver.resolveBorrower(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Lakshmi")),
            mutating = false,
            allowNew = false,
            hi = false,
        )
        val clarifyLaxmi = ((laxmi as EntityResolver.BorrowerResolution.Stop).understanding as Understanding.Clarify)
        assertTrue(clarifyLaxmi.question.contains("Did you mean Laxmi", ignoreCase = true))
        assertEquals("b3", clarifyLaxmi.choices.first().interpretation.resolvedBorrowerId)

        val puja = resolver.resolveBorrower(
            Interpretation(IntentType.CREATE_LOAN, Entities(borrowerName = "Puja")),
            mutating = true,
            allowNew = true,
            hi = false,
        )
        val clarifyPuja = ((puja as EntityResolver.BorrowerResolution.Stop).understanding as Understanding.Clarify)
        assertTrue(clarifyPuja.question.contains("Pooja Devi", ignoreCase = true))
        assertTrue(clarifyPuja.choices.any { it.interpretation.resolvedBorrowerId == "b4" })
        assertTrue(clarifyPuja.choices.any { it.interpretation.resolvedBorrowerId == "new" })
    }

    @Test fun `asks before linking cross script Devanagari name to existing Latin borrower`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val cross = resolver.resolveBorrower(
            Interpretation(IntentType.CREATE_LOAN, Entities(borrowerName = "राम कुमार")),
            mutating = true,
            allowNew = true,
            hi = false,
        )
        val clarify = ((cross as EntityResolver.BorrowerResolution.Stop).understanding as Understanding.Clarify)
        assertTrue(clarify.question.contains("Ram Kumar"))
        assertTrue(clarify.choices.any { it.interpretation.resolvedBorrowerId == "b5" })
        assertTrue(clarify.choices.any { it.interpretation.resolvedBorrowerId == "new" })
    }

    @Test fun `handles unknown borrower safely for mutating vs query flows`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val createNew = resolver.resolveBorrower(
            Interpretation(IntentType.CREATE_LOAN, Entities(borrowerName = "Sakshi")),
            mutating = true,
            allowNew = true,
            hi = false,
        )
        assertTrue(createNew is EntityResolver.BorrowerResolution.New)
        assertEquals("Sakshi", (createNew as EntityResolver.BorrowerResolution.New).name)

        val queryMissingWithText = resolver.resolveBorrower(
            Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "Sakshi", amountPaise = 200_000L)),
            mutating = true,
            allowNew = false,
            hi = false,
            userText = "Sakshi paid 2000",
        )
        val clarify = ((queryMissingWithText as EntityResolver.BorrowerResolution.Stop).understanding as Understanding.Clarify)
        assertTrue(clarify.choices.any { it.interpretation.intent == IntentType.CREATE_LOAN })
        assertTrue(clarify.choices.any { it.interpretation.intent == IntentType.ADD_BORROWER })

        val archivedHiddenForMutation = resolver.resolveBorrower(
            Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "Old Borrower")),
            mutating = true,
            allowNew = false,
            hi = false,
        )
        assertTrue((archivedHiddenForMutation as EntityResolver.BorrowerResolution.Stop).understanding is Understanding.Reject)
    }

    @Test fun `extracts multiple borrowers and respects full name over shared first name`() = runBlocking {
        val resolver = EntityResolver(seededLedger())
        val both = resolver.explicitMultipleBorrowerIds("how much from Laxmi and Pooja", null)
        assertEquals(listOf("b3", "b4"), both.sorted())

        // "Rahul Sharma" mentions only b1 cleanly without spuriously matching Rahul Verma (b2).
        val singleFull = resolver.explicitMultipleBorrowerIds("Rahul Sharma ka balance batao", null)
        assertTrue(singleFull.isEmpty())

        val recovered = resolver.recoverExplicitBorrower(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE),
            "Rahul Sharma ka hisaab",
            hasAllLoans = false,
        )
        assertEquals("b1", recovered.resolvedBorrowerId)
    }

    @Test fun `chooseLoan clarifies when borrower has multiple open loans`() = runBlocking {
        val ledger = seededLedger()
        val resolver = EntityResolver(ledger)
        val laxmi = ledger.portfolio().borrowers.first { it.borrower.id == "b3" }

        val clar = resolver.chooseLoan(
            Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "Laxmi", amountPaise = 100_000L)),
            laxmi,
            open = true,
        ) { Understanding.Reply("picked ${it.loan.id}") }
        assertTrue(clar is Understanding.Clarify)
        assertEquals(2, (clar as Understanding.Clarify).choices.size)
        assertEquals(listOf("l1", "l2"), clar.choices.mapNotNull { it.interpretation.resolvedLoanId })

        val pooja = ledger.portfolio().borrowers.first { it.borrower.id == "b4" }
        val noLoan = resolver.chooseLoan(
            Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "Pooja Devi", amountPaise = 100_000L)),
            pooja,
            open = true,
        ) { Understanding.Reply("unreachable") }
        assertTrue(noLoan is Understanding.Reject)

        assertTrue(EntityResolver.nameAppearsIn("Lakshmi paid 500", "Laxmi"))
        assertFalse(EntityResolver.nameAppearsIn("all borrowers summary", "Laxmi"))
    }
}
