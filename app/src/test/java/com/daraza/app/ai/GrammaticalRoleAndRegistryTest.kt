package com.daraza.app.ai

import com.daraza.app.ai.action.NluValidator
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentRegistry
import com.daraza.app.ai.intent.IntentSchema
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.MoneyDirection
import com.daraza.app.ai.intent.UtteranceTense
import com.daraza.app.ai.action.ValidationStatus
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.finance.Fx
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrammaticalRoleAndRegistryTest {
    @Test fun `distinguishes Hindi postpositions ko ne mere se and future promises`() {
        val koLend = GrammaticalRoleAnalyzer.analyze("Rahul ko paise diye")
        assertEquals(MoneyDirection.SPEAKER_TO_PERSON, koLend.direction)
        assertEquals(UtteranceTense.COMPLETED, koLend.tense)
        assertTrue(koLend.isCreateLoanStatement)
        assertFalse(koLend.isExplicitRepaymentStatement)

        val neRepay = GrammaticalRoleAnalyzer.analyze("Rahul ne paise diye")
        assertEquals(MoneyDirection.PERSON_TO_SPEAKER, neRepay.direction)
        assertEquals(UtteranceTense.COMPLETED, neRepay.tense)
        assertTrue(neRepay.isExplicitRepaymentStatement)
        assertFalse(neRepay.isCreateLoanStatement)

        val mereSeBorrow = GrammaticalRoleAnalyzer.analyze("Rahul ne mere se paise liye")
        assertEquals(MoneyDirection.SPEAKER_TO_PERSON, mereSeBorrow.direction)
        assertEquals(UtteranceTense.COMPLETED, mereSeBorrow.tense)
        assertTrue(mereSeBorrow.isCreateLoanStatement)
        assertTrue("from_me/mere_se" in mereSeBorrow.postpositionEvidence)

        val hindiLend = GrammaticalRoleAnalyzer.analyze("मंथ्स ने मेरे से ₹2000 लिए 5% ब्याज पर")
        assertEquals(MoneyDirection.SPEAKER_TO_PERSON, hindiLend.direction)
        assertTrue(hindiLend.isCreateLoanStatement)

        val futurePromise = GrammaticalRoleAnalyzer.analyze("Woh kal lauta dega")
        assertEquals(MoneyDirection.PERSON_TO_SPEAKER, futurePromise.direction)
        assertEquals(UtteranceTense.FUTURE_PROMISE, futurePromise.tense)
        assertTrue(futurePromise.isFutureRepaymentPromise)
        assertFalse(futurePromise.isExplicitRepaymentStatement)

        val interestQuery = GrammaticalRoleAnalyzer.analyze("Kitna byaaj mila?")
        assertEquals(UtteranceTense.QUERY, interestQuery.tense)
        assertTrue(interestQuery.isInterestQuery)
        assertFalse(interestQuery.isExplicitRepaymentStatement)

        val whatIf = GrammaticalRoleAnalyzer.analyze("Agar Rahul 1000 wapas de de toh?")
        assertEquals(UtteranceTense.HYPOTHETICAL, whatIf.tense)
        assertTrue(whatIf.isHypotheticalRepayment)

        val whatIfGiveMe = GrammaticalRoleAnalyzer.analyze(
            "what if Rahul give me rupees 5000 on January 1st and what will be the interest on November 27",
        )
        assertEquals(UtteranceTense.HYPOTHETICAL, whatIfGiveMe.tense)
        assertTrue(whatIfGiveMe.isHypotheticalRepayment)
        assertFalse(whatIfGiveMe.isCreateLoanStatement)

        val whatIsAsrGiveMe = GrammaticalRoleAnalyzer.analyze(
            "what is Rahul give me rupees 5000 on January 1st and what will be the interest on November 27",
        )
        assertEquals(UtteranceTense.HYPOTHETICAL, whatIsAsrGiveMe.tense)
        assertTrue(whatIsAsrGiveMe.isHypotheticalRepayment)
        assertFalse(whatIsAsrGiveMe.isCreateLoanStatement)

        // Negative cases: lending hypotheticals and factual past-tense questions must not be misclassified as hypothetical repayments.
        val whatIfLend = GrammaticalRoleAnalyzer.analyze("what if I give Rahul rupees 5000 on January 1st")
        assertFalse(whatIfLend.isHypotheticalRepayment)
        assertTrue(whatIfLend.isCreateLoanStatement)

        val pastInterestQ = GrammaticalRoleAnalyzer.analyze("what is the interest Rahul paid me?")
        assertFalse(pastInterestQ.isHypotheticalRepayment)
        assertTrue(pastInterestQ.isInterestQuery)
    }

    @Test fun `intent registry covers all intents without inflating compact local prompt`() {
        val specs = IntentRegistry.allSpecs()
        assertEquals(IntentType.entries.size, specs.size)
        assertEquals(specs.size, specs.map { it.id }.toSet().size)

        specs.forEach { spec ->
            assertEquals(!spec.intent.changesData, spec.isReadOnly)
            assertEquals(spec.intent.changesData, spec.requiresConfirmation)
            assertNotNull(IntentRegistry.byId(spec.id))
        }

        // Critical invariant: local prompt remains compact and manually tuned rather than auto-expanded from registry.
        val compactPrompt = IntentSchema.compactLocalPrompt(LocalDate.of(2027, 3, 1), "English")
        assertTrue("compactLocalPrompt grew unexpectedly", compactPrompt.length < 2500)
        assertFalse(compactPrompt.contains(IntentRegistry.specFor(IntentType.CREATE_LOAN).description))

        // Declarative missing field checks
        assertEquals(
            listOf("borrower_name", "principal", "interest_rate"),
            IntentRegistry.missingRequiredFields(Interpretation(IntentType.CREATE_LOAN)),
        )
        assertEquals(
            listOf("interest_period", "loan_type"),
            IntentRegistry.missingRequiredFields(
                Interpretation(
                    IntentType.CREATE_LOAN,
                    Entities(borrowerName = "Ravi", principalPaise = 500_000L, rate = "2"),
                ),
            ),
        )
        assertEquals(
            listOf("compounding", "maturity_date"),
            IntentRegistry.missingRequiredFields(
                Interpretation(
                    IntentType.CREATE_LOAN,
                    Entities(
                        borrowerName = "Ravi",
                        principalPaise = 500_000L,
                        rate = "2",
                        ratePeriod = InterestRatePeriod.MONTHLY,
                        interestType = InterestCalculationType.COMPOUND,
                        loanType = LoanType.FIXED_TERM,
                    ),
                ),
            ),
        )
    }

    @Test fun `NluValidator returns typed validation outcomes and guards future promises and history locks`() = runBlocking {
        val ledger = FakeLedger().apply {
            borrower("b1", "Rahul Sharma")
            borrower("b2", "Rahul Verma")
            borrower("b3", "Laxmi")
            val rep = Fx.repayment(
                id = "r1",
                date = "2027-02-15",
                interestPaise = 0L,
                principalPaise = Fx.rs(500),
                loanId = "l2",
            )
            loan("l1", "b1", rupees = 10_000, lending = "2027-01-01")
            loan("l2", "b3", rupees = 5_000, lending = "2027-01-01", repayments = listOf(rep))
        }
        val validator = NluValidator(ledger, CountingIds())

        val queryRes = validator.validateStructured(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Laxmi")),
            userText = "How much does Laxmi owe?",
        )
        assertEquals(ValidationStatus.VALID_READ_ONLY, queryRes.status)
        assertTrue(queryRes.spec.isReadOnly)

        val propRes = validator.validateStructured(
            Interpretation(
                IntentType.CREATE_LOAN,
                Entities(
                    borrowerName = "Sakshi",
                    principalPaise = 200_000L,
                    rate = "2",
                    ratePeriod = InterestRatePeriod.MONTHLY,
                    loanType = LoanType.OPEN_ENDED,
                ),
            ),
            userText = "I lent Sakshi 2000 at 2% monthly open ended",
        )
        assertEquals(ValidationStatus.VALID_MUTATION_PROPOSAL, propRes.status)
        assertTrue(propRes.spec.requiresConfirmation)

        val missingRes = validator.validateStructured(
            Interpretation(IntentType.CREATE_LOAN, Entities(borrowerName = "Sakshi")),
            userText = "I gave loan to Sakshi",
        )
        assertEquals(ValidationStatus.MISSING_REQUIRED_FIELDS, missingRes.status)
        assertTrue("principal" in missingRes.missingFields)

        val ambigRes = validator.validateStructured(
            Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(borrowerName = "Rahul")),
            userText = "Rahul ka hisaab batao",
        )
        assertEquals(ValidationStatus.AMBIGUOUS, ambigRes.status)
        assertEquals(2, (ambigRes.understanding as Understanding.Clarify).choices.size)

        // Standalone future promise misclassified as RECORD_REPAYMENT must clarify rather than record a completed repayment.
        val futurePromiseRes = validator.validateStructured(
            Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "Laxmi", amountPaise = 100_000L)),
            userText = "Laxmi kal 1000 lauta degi",
        )
        assertTrue(futurePromiseRes.understanding is Understanding.Clarify)
        assertTrue((futurePromiseRes.understanding as Understanding.Clarify).choices.any { it.interpretation.intent == IntentType.SIMULATE_REPAYMENT })

        // History lock preserved: editing principal on a loan with existing repayments is rejected.
        val lockedEditRes = validator.validateStructured(
            Interpretation(IntentType.EDIT_LOAN, Entities(borrowerName = "Laxmi", principalPaise = 700_000L)),
            userText = "Change Laxmi loan amount to 7000",
        )
        assertEquals(ValidationStatus.INVALID_VALUE, lockedEditRes.status)
        assertTrue(lockedEditRes.understanding is Understanding.Reject)
    }
}
