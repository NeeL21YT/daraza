package com.daraza.app.ai

import com.daraza.app.ai.action.NameMatcher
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
import org.junit.Assert.assertNotEquals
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

        // Broken / village English cases
        val villageGiveLend = GrammaticalRoleAnalyzer.analyze("give Riya 5000 3% month open")
        assertTrue(villageGiveLend.isCreateLoanStatement)
        assertFalse(villageGiveLend.isExplicitRepaymentStatement)

        val villageTakeLend = GrammaticalRoleAnalyzer.analyze("Meena take 3000 from me 4% month")
        assertTrue(villageTakeLend.isCreateLoanStatement)

        val villageRepay = GrammaticalRoleAnalyzer.analyze("Rahul give me 2000 today remaining")
        assertTrue(villageRepay.isExplicitRepaymentStatement)
        assertFalse(villageRepay.isCreateLoanStatement)

        val villageReceived = GrammaticalRoleAnalyzer.analyze("got 1500 from Rahul yestarday")
        assertTrue(villageReceived.isExplicitRepaymentStatement)

        val villageFuturePromise = GrammaticalRoleAnalyzer.analyze("Rahul will give me 2000 tmrw")
        assertTrue(villageFuturePromise.isFutureRepaymentPromise)
        assertFalse(villageFuturePromise.isExplicitRepaymentStatement)

        val villageWhatIf = GrammaticalRoleAnalyzer.analyze("spose Rahul giving me 5000 Janury 1 what intrst Novmber 27")
        assertTrue(villageWhatIf.isHypotheticalRepayment)

        val villageWhatIsDropped = GrammaticalRoleAnalyzer.analyze("what is Rahul give 5000 Jan 1 what intrst Nov 27")
        assertTrue(villageWhatIsDropped.isHypotheticalRepayment)
        assertFalse(villageWhatIsDropped.isCreateLoanStatement)

        val villageLoanQ = GrammaticalRoleAnalyzer.analyze("when rahul take loan")
        assertTrue(villageLoanQ.isLoanDetailsQuery)
        assertFalse(villageLoanQ.isCreateLoanStatement)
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

        // Broken English KeywordIntent fallback checks
        assertEquals(IntentType.GET_OUTSTANDING_BALANCE, com.daraza.app.ai.intent.KeywordIntent.interpret("who owe most")?.intent)
        assertEquals(com.daraza.app.ai.intent.QueryFocus.TOP_BORROWER, com.daraza.app.ai.intent.KeywordIntent.interpret("who owe most")?.entities?.focus)
        assertEquals(IntentType.GET_OUTSTANDING_BALANCE, com.daraza.app.ai.intent.KeywordIntent.interpret("rahul balnce pending how much")?.intent)
        assertEquals(IntentType.GET_INTEREST_SUMMARY, com.daraza.app.ai.intent.KeywordIntent.interpret("rahul intrest how much Octuber 13")?.intent)
        assertEquals(IntentType.GET_LOAN_DETAILS, com.daraza.app.ai.intent.KeywordIntent.interpret("when rahul take loan")?.intent)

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

        // Verbless Hinglish ko loans, giving + parso simulation, elongated phonetic names, and definitional Qs
        assertTrue(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("Neha ko ek lakh 12% saalana 6 mahine baad"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("Mohan ko 3000 0% no interest anytime"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("Reema ko 10000 1.5% monthly compound quarterly due next year"))
        assertFalse(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("Rahul ko kitna dena hai"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment("agar Laxmi giving 1500 parso what interest after 2 month"))
        assertTrue(com.daraza.app.ai.intent.KeywordIntent.isConceptualQuestion("what is the difference between simple and compound interest"))
        assertFalse(com.daraza.app.ai.intent.KeywordIntent.isConceptualQuestion("what is Rahul balance"))
        assertFalse(com.daraza.app.ai.intent.KeywordIntent.isConceptualQuestion("Explain Kamla's interest"))
        assertFalse(com.daraza.app.ai.intent.KeywordIntent.isConceptualQuestion("What is total lent?"))
        assertEquals(NameMatcher.phoneticKey("Pooja"), NameMatcher.phoneticKey("Poooja"))
        assertNotEquals(NameMatcher.phoneticKey("Priya"), NameMatcher.phoneticKey("Riya"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("अमित ने पाँच हजार रुपये लिए 2% पर"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement("रिया ने मेरे से ₹2000 लिए 3% ब्याज पर"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement("प्रिया ने ₹3000 लौटाए"))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement("अमित ने ₹2000 दिए"))
    }

    @Test fun `negated non-payment hypotheticals route to projection queries and never trigger repayment simulation`() {
        val negatedHypotheticals = listOf(
            "if Rekha doesn't pays me till August 2027 how much she has to pay me",
            "if Rekha does not pay me till August 2027 how much interest will I earn",
            "if Rekha doesn't pay anything till August 2027",
            "if Rekha pays nothing till Aug 2027",
            "if Rekha makes no payment till Aug 2027",
            "without paying till August 2027 how much will Rekha owe",
            "agar Rekha August 2027 tak paise nahi deti to kitna dena hoga",
            "अगर रेखा अगस्त 2027 तक पैसे नहीं देती तो उसे कितना देना होगा",
            "अगर कोई भुगतान न हो तो अगस्त 2027 तक कितना ब्याज बनेगा",
            "बिना किसी भुगतान के अगस्त 2027 तक कितना बकाया होगा",
        )
        for (phrase in negatedHypotheticals) {
            val g = GrammaticalRoleAnalyzer.analyze(phrase)
            assertTrue("Expected negated non-payment hypothetical for: $phrase", g.isNegatedNonPaymentHypothetical)
            assertFalse("Must not classify as repayment simulation for: $phrase", g.isHypotheticalRepayment)
            assertFalse("Must not classify as explicit repayment for: $phrase", g.isExplicitRepaymentStatement)
            assertFalse("Must not classify as future promise for: $phrase", g.isFutureRepaymentPromise)
            assertEquals("Expected QUERY tense for: $phrase", UtteranceTense.QUERY, g.tense)
        }
        assertTrue(GrammaticalRoleAnalyzer.looksLikeBalanceQuery("if Rekha doesn't pays me till August 2027 how much she has to pay me"))
        assertEquals(
            IntentType.GET_OUTSTANDING_BALANCE,
            com.daraza.app.ai.intent.KeywordIntent.interpret("if Rekha doesn't pays me till August 2027 how much she has to pay me")?.intent,
        )

        // Contrast with a negated-then-positive payment hypothesis (stays SIMULATE_REPAYMENT).
        val partialContrast = GrammaticalRoleAnalyzer.analyze("if Rahul doesn't pay in Jan but pays 2000 in Feb")
        assertFalse(partialContrast.isNegatedNonPaymentHypothetical)
        assertTrue(partialContrast.isHypotheticalRepayment)

        // Standalone negated non-repayments must never be mistaken for completed repayments or promises.
        for (stmt in listOf("Rahul didn't pay 2000", "Rahul ne 2000 nahi diye", "राहुल ने 2000 नहीं दिए", "Rahul won't pay tomorrow")) {
            assertTrue("Expected negated statement for: $stmt", GrammaticalRoleAnalyzer.isNegatedNonPaymentStatement(stmt))
            assertFalse("Must not record repayment for: $stmt", GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(stmt))
            assertFalse("Must not record promise for: $stmt", GrammaticalRoleAnalyzer.isFutureRepaymentPromise(stmt))
        }

        // No-interest loan phrases must never trip non-payment negation.
        assertFalse(GrammaticalRoleAnalyzer.isNegatedNonPaymentStatement("मैंने रिया को ₹2000 उधार दिए कोई ब्याज नहीं लिया"))
    }
}
