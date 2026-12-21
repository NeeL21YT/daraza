package com.daraza.app.ai

import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.KeywordIntent
import com.daraza.app.ai.intent.MoneyDirection
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.intent.UtteranceTense
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.finance.LoanOperations
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.finance.Fx
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent regression suite for realistic Hindi/Hinglish lending, repayment, query,
 * what-if simulation, direction/tense, ambiguity, edge-case, and 5-step demo prompts.
 */
class HinglishPromptRegressionTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun seededLedger(): FakeLedger = FakeLedger(today = today).apply {
        val r = borrower("b-rh", "Rahul")
        val a = borrower("b-am", "Amit")
        val p = borrower("b-pr", "Priya")
        val s = borrower("b-su", "Suresh")
        val m = borrower("b-mo", "Mohan")
        val pastRep = Fx.repayment(
            id = "rep-am-1",
            date = "2026-12-01",
            interestPaise = Fx.rs(300),
            principalPaise = 0L,
            loanId = "l-am",
        )
        loan("l-rh", r.id, rupees = 10_000, lending = "2026-11-01", rate = "2")
        loan("l-am", a.id, rupees = 15_000, lending = "2026-11-01", rate = "2", repayments = listOf(pastRep))
        loan("l-pr", p.id, rupees = 5_000, lending = "2026-11-01", rate = "2")
        loan("l-su", s.id, rupees = 8_000, lending = "2026-11-01", rate = "2")
        loan("l-mo", m.id, rupees = 20_000, lending = "2026-11-01", rate = "2", type = LoanType.FIXED_TERM, maturity = "2027-02-01")
    }

    private fun parse(json: String): Interpretation =
        (IntentParser.parse(json) as ParseOutcome.Parsed).interpretation

    @Test fun `create loan prompts extract principal, pre-rate periods, zero interest, compound, and fixed terms`() = runTest {
        val validator = IntentValidator(seededLedger(), CountingIds())

        // 1.1 Basic monthly loan asks open-ended vs fixed-term
        val c1 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Rahul ko 5000 rupaye diye 2% monthly interest par.") as Understanding.Clarify
        assertTrue(c1.question.contains("₹5,000.00") && c1.question.contains("2% per month"))

        // 1.2 Fixed 3 months asks missing interest rate
        val c2 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Amit ko aaj 15000 udhaar diye, 3 mahine ke liye.") as Understanding.Clarify
        assertTrue(c2.question.contains("interest rate", ignoreCase = true))

        // 1.3 No-interest loan extracts 0%
        val c3 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Priya ko 2500 diye bina byaaj ke.") as Understanding.Clarify
        assertTrue(c3.question.contains("0%"))

        // 1.4 Period appearing BEFORE rate number ("har mahine 1.5%") is extracted cleanly
        assertEquals("1.5" to InterestRatePeriod.MONTHLY, EntityExtractor.extractRateFromText("Suresh ko 10000 rupaye diye, har mahine 1.5% compound interest lagega."))
        val c4 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Suresh ko 10000 rupaye diye, har mahine 1.5% compound interest lagega.") as Understanding.Clarify
        assertTrue("Expected compounding frequency question, got: ${c4.question}", c4.question.contains("added to the balance", ignoreCase = true))
        val c4Type = validator.validate(c4.choices[0].interpretation, fromChoice = true) as Understanding.Clarify
        val c4Prop = (validator.validate(c4Type.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals(1_000_000L, c4Prop.principalPaise)
        assertEquals("1.5", c4Prop.rate)
        assertEquals(InterestRatePeriod.MONTHLY, c4Prop.ratePeriod)
        assertEquals(InterestCalculationType.COMPOUND, c4Prop.calculationType)
        assertEquals(CompoundingFrequency.MONTHLY, c4Prop.compounding)

        // 7.1 45-day fixed-term simple loan proposes directly
        val p71 = (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Rahul ko 10000 diye 2% monthly simple interest par, 45 din ke liye.") as Understanding.Propose).action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, p71.loanType)
        assertEquals("2027-02-05", p71.maturityDate)
        assertTrue(p71.card.rows.any { it.value.contains("10,286.67") })

        // 7.2 Quarterly compounding without rate asks missing rate while preserving compounding
        val c72 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Amit ko 15000 diye, quarterly compounding ke saath.") as Understanding.Clarify
        assertTrue(c72.question.contains("interest rate", ignoreCase = true))
        assertEquals(CompoundingFrequency.QUARTERLY, EntityExtractor.extractAll("Amit ko 15000 diye, quarterly compounding ke saath.", today).compounding)
    }

    @Test fun `repayment, full payoff, loan close, adjust-karo, and same-day repeat prompts behave safely`() = runTest {
        val ledger = seededLedger()
        val validator = IntentValidator(ledger, CountingIds())

        // 2.1 Partial repayment asks remaining vs full basis
        val r1 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Rahul ne aaj 1000 rupaye wapas kiye.") as Understanding.Clarify
        assertTrue(r1.question.contains("₹9,340.00"))

        // 2.2 Partial repayment with future remainder phrase records only ₹500 today
        val r2 = (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Amit ne 500 diye, baaki baad mein dega.") as Understanding.Propose).action as RecordRepaymentAction
        assertEquals(50_000L, r2.amountPaise)

        // 2.3 Full payoff offers a 1-tap full balance settlement button
        val r3 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Priya ne poora paisa lauta diya.") as Understanding.Clarify
        assertEquals(1, r3.choices.size)
        assertTrue(r3.choices[0].label.contains("5,170.00"))
        val r3Prop = (validator.validate(r3.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals(517_000L, r3Prop.amountPaise)

        // 2.5 Interest-only repayment keeps principal unchanged (even without LLM help)
        val r5 = (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Mohan ne 500 rupaye interest ke diye, principal same rakhna.") as Understanding.Propose).action as RecordRepaymentAction
        assertEquals(50_000L, r5.amountPaise)
        assertTrue(r5.card.rows.any { it.label == "Goes to interest" && it.value == "₹500.00" })
        assertTrue(r5.card.rows.any { it.label == "Goes to principal" && it.value == "₹0.00" })

        // 6.4 Close loan offers full settlement confirmation rather than edit-rate/amount prompt
        val close = validator.validate(parse("""{"intent":"EDIT_LOAN","entities":{"borrower_name":"Rahul"}}"""), "Rahul ka loan close kar do.") as Understanding.Clarify
        assertTrue(close.question.contains("settling", ignoreCase = true))
        assertTrue(close.choices.any { it.label.contains("10,340.00") })

        // 7.3 "repay kiye ... adjust karo" MUST stay a repayment, never EditLoanAction
        val r73 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Priya ne 3000 repay kiye, pehle interest aur phir principal mein adjust karo.") as Understanding.Clarify
        assertTrue("Expected partial repayment basis prompt, got: ${r73.question}", r73.question.contains("reduces Priya's principal", ignoreCase = true))
        val r73Prop = (validator.validate(r73.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals(300_000L, r73Prop.amountPaise)

        // 7.5 Rate change "2% se 1.5%" selects TARGET rate 1.5%, never 2% (even when LLM echoes old rate 2%)
        val edit75 = (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Rahul ka interest rate 2% se 1.5% kar do, aaj se.") as Understanding.Propose).action as EditLoanAction
        assertEquals("1.5", edit75.newRate)
        val edit75Override = (validator.validate(parse("""{"intent":"EDIT_LOAN","entities":{"borrower_name":"Rahul","interest_rate":2}}"""), "Rahul ka interest rate 2% se 1.5% kar do, aaj se.") as Understanding.Propose).action as EditLoanAction
        assertEquals("1.5", edit75Override.newRate)

        // 7.6 Same-day repeated payments clarify single vs combined instead of silently dropping the 2nd ₹500
        val dup76 = validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Ek hi din mein Rahul ne do baar 500 rupaye diye.") as Understanding.Clarify
        assertEquals(2, dup76.choices.size)
        assertTrue(dup76.choices[0].label.contains("₹500.00"))
        assertTrue(dup76.choices[1].label.contains("₹1,000.00"))
    }

    @Test fun `queries, relative negated projections, rate what-if, direction guards, and ambiguities behave safely`() = runTest {
        val ledger = seededLedger()
        val validator = IntentValidator(ledger, CountingIds())

        // 3.1, 3.2, 3.3, 3.5, 3.6 KeywordIntent + validator coverage
        assertEquals(LedgerQuery.Outstanding("b-rh"), (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Rahul ka abhi total kitna baki hai?") as Understanding.Query).query)
        assertEquals(IntentType.GET_INTEREST_SUMMARY, KeywordIntent.interpret("Amit ne ab tak kitna interest diya?")?.intent)
        assertEquals(IntentType.GET_OUTSTANDING_BALANCE, KeywordIntent.interpret("Mere sabhi borrowers se kitna paisa aana baki hai?")?.intent)
        assertEquals(IntentType.GET_INTEREST_SUMMARY, KeywordIntent.interpret("Is mahine mujhe kitna interest milega?")?.intent)
        assertEquals(IntentType.GET_OUTSTANDING_BALANCE, KeywordIntent.interpret("Sabse zyada outstanding kis borrower ka hai?")?.intent)

        // 3.4 Relative future duration in negated non-payment projects to 22 Mar 2027 (NOT today)
        val q34 = (validator.validate(parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rahul"}}"""), "Agar Rahul agle 3 mahine payment nahi karta toh kitna dena padega?") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals("b-rh", q34.borrowerId)
        assertEquals(LocalDate.of(2027, 3, 22), q34.asOfDate)

        // 4.1 What-if repayment with aaj
        val sim41 = (validator.validate(Interpretation(IntentType.UNKNOWN_INTENT), "Agar Rahul aaj 2000 rupaye de de toh kitna baki rahega?") as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(200_000L, sim41.amountPaise)
        assertEquals(LocalDate.of(2026, 12, 22), sim41.repaymentDate)

        // 4.3 Hypothetical rate comparison must NOT propose EditLoanAction directly
        val cmp43 = validator.validate(parse("""{"intent":"EDIT_LOAN","entities":{"borrower_name":"Priya","interest_rate":1}}"""), "Agar main Priya ko 2% ki jagah 1% interest kar doon toh kya difference hoga?") as Understanding.Clarify
        assertTrue(cmp43.question.contains("what-if comparison", ignoreCase = true))
        assertTrue(cmp43.choices.any { it.label.contains("1%") })

        // 4.4 Negated non-payment with both duration & absolute month uses August 2027
        val q44 = (validator.validate(parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Mohan","month":"2027-08"}}"""), "Agar Mohan 3 mahine tak payment nahi karta toh August mein kitna outstanding hoga?") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals(LocalDate.of(2027, 8, 31), q44.asOfDate)

        // 5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 5.7 Direction & tense checks
        assertTrue(GrammaticalRoleAnalyzer.analyze("Rahul ko paise diye").isCreateLoanStatement)
        assertTrue(GrammaticalRoleAnalyzer.analyze("Rahul ne paise diye").isExplicitRepaymentStatement)
        val borrowed53 = GrammaticalRoleAnalyzer.analyze("Maine Rahul se paise liye")
        assertTrue(borrowed53.isSpeakerBorrowedStatement)
        assertFalse(borrowed53.isCreateLoanStatement)
        assertEquals(MoneyDirection.PERSON_TO_SPEAKER, borrowed53.direction)
        assertTrue(validator.validate(parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul"}}"""), "Maine Rahul se paise liye") is Understanding.Reject)

        assertTrue(GrammaticalRoleAnalyzer.analyze("Rahul ne mujhe 500 diye").isExplicitRepaymentStatement)
        val future55 = GrammaticalRoleAnalyzer.analyze("Rahul kal 1000 dega")
        assertTrue(future55.isFutureRepaymentPromise)
        assertEquals(UtteranceTense.FUTURE_PROMISE, future55.tense)

        val oblig56 = GrammaticalRoleAnalyzer.analyze("Rahul ne 1000 dene hain")
        assertTrue(oblig56.isOutstandingObligation)
        assertFalse(oblig56.isExplicitRepaymentStatement)
        val q56 = (validator.validate(parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul","amount":1000}}"""), "Rahul ne 1000 dene hain") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals("b-rh", q56.borrowerId)

        assertTrue(GrammaticalRoleAnalyzer.analyze("Rahul ko aur 500 diye").isCreateLoanStatement)

        // 6.2, 6.3, 6.5, 6.6 Ambiguous prompts must clarify without proposing mutations
        for (ambig in listOf(
            "Uska interest badha do." to """{"intent":"EDIT_LOAN","entities":{}}""",
            "Kal wale paise adjust kar do." to """{"intent":"EDIT_LOAN","entities":{}}""",
            "5000 ka hisaab change kar do." to """{"intent":"EDIT_LOAN","entities":{"principal":5000}}""",
            "Maine usko paise diye." to """{"intent":"CREATE_LOAN","entities":{}}""",
        )) {
            assertTrue("Expected Clarify for '${ambig.first}'", validator.validate(parse(ambig.second), ambig.first) is Understanding.Clarify)
        }
    }

    @Test fun `five-step stateful demo sequence matches expected interpretations and exact paise ledger`() = runTest {
        val demo = FakeLedger(today = today)
        val dv = IntentValidator(demo, CountingIds())

        // Step 1: Create ₹30,000 open-ended loan at 2%/mo simple
        val s1a = dv.validate(parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":30000,"interest_rate":2,"interest_period":"MONTHLY","interest_type":"SIMPLE"}}"""), "Rahul ko 30,000 rupaye diye, 2% monthly simple interest par.") as Understanding.Clarify
        val s1b = (dv.validate(s1a.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals("Rahul", s1b.borrowerName)
        assertEquals(3_000_000L, s1b.principalPaise)
        assertEquals(LoanType.OPEN_ENDED, s1b.loanType)

        val r = demo.borrower("demo-rh", "Rahul")
        demo.loan("demo-l1", r.id, rupees = 30_000, lending = "2026-12-22", rate = "2", period = InterestRatePeriod.MONTHLY, type = LoanType.OPEN_ENDED)

        // Step 2: Record ₹1,000 repayment today
        val s2a = dv.validate(parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul","amount":1000,"date":"2026-12-22"}}"""), "Rahul ne aaj 1,000 rupaye wapas kiye.") as Understanding.Clarify
        val s2b = (dv.validate(s2a.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals(100_000L, s2b.amountPaise)
        val prep = (LoanOperations.prepareRepayment(demo.snapshots.single(), NewRepayment("demo-l1", Money(100_000L), today, PaymentMethod.CASH, id = "rep-1"), "rep-1", Fx.T0, today) as DomainResult.Success).value
        demo.snapshots[0] = demo.snapshots[0].copy(repayments = listOf(prep.repayment))
        val balAfter2 = (demo.balanceOn("demo-l1", today) as DomainResult.Success).value
        assertEquals(2_900_000L, balAfter2.outstandingPrincipal.paise)
        assertEquals(0L, balAfter2.totalInterest.paise)
        assertEquals(2_900_000L, balAfter2.totalOutstanding.paise)

        // Step 3: Check current balance
        val s3 = (dv.validate(parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}"""), "Rahul ka abhi kitna baki hai?") as Understanding.Query).query
        assertTrue(LedgerQueryService(demo).answer(s3).summary.contains("₹29,000.00"))

        // Step 4: Negated future projection to 13 Aug 2027
        val s4 = (dv.validate(parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rahul","date":"2027-08-13"}}"""), "Agar Rahul August 13, 2027 tak payment nahi karta toh kitna dena hoga?") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals(LocalDate.of(2027, 8, 13), s4.asOfDate)
        val ans4 = LedgerQueryService(demo).answer(s4)
        assertTrue(ans4.summary.contains("₹33,466.00") && ans4.summary.contains("₹29,000.00") && ans4.summary.contains("₹4,466.00"))

        // Step 5: Immediate Hinglish "abhi" what-if simulation without extra date prompt
        val s5 = (dv.validate(parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rahul","amount":5000}}"""), "Rahul agar abhi 5,000 de de toh kitna baki rahega?") as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(500_000L, s5.amountPaise)
        assertEquals(today, s5.repaymentDate)
        val ans5 = LedgerQueryService(demo).answer(s5)
        assertTrue(ans5.summary.contains("₹24,000.00") && ans5.summary.contains("₹24,480.00") && ans5.summary.contains("₹100.00"))
    }

    @Test fun `Hindi full payoff after stale what-if preview never inherits old amount or FULL_PRINCIPAL basis`() = runTest {
        val ledger = FakeLedger(today = today).apply {
            val rk = borrower("b-rk", "Rekha")
            loan("l-rk", rk.id, rupees = 29_000, lending = "2026-12-22", rate = "2", type = LoanType.FIXED_TERM, maturity = "2027-03-22")
        }
        val validator = IntentValidator(ledger, CountingIds())
        val staleWhatIfReply = "अनुमान (कुछ सेव नहीं हुआ): यदि Rekha 22 दिस॰ 2026 को ₹3,000.00 लौटाते हैं, तो ₹0.00 ब्याज में जाएगा और ₹3,000.00 से मूलधन घटेगा, और ₹26,000.00 बकाया रहेगा।"
        val phrase = "रेखा ने मुझे आज पूरा पैसे लौटा दिए हैं"

        assertTrue(EntityExtractor.mentionsFullPayoff(phrase))
        assertEquals(null, EntityExtractor.parsePrincipalBasisFromText(phrase))
        assertTrue(GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(phrase))
        assertFalse(GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(phrase))
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.FULL_PRINCIPAL, EntityExtractor.parsePrincipalBasisFromText("पूरी मूल राशि"))

        // Even right after a ₹3,000 what-if preview and even if a local model misclassifies as SIMULATE_REPAYMENT,
        // it must offer 1-tap full settlement of ₹29,000.00 (never simulate ₹3,000.00!).
        for (modelJson in listOf(
            """{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rekha","amount":3000}}""",
            """{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rekha"}}""",
            """{"intent":"UNKNOWN_INTENT","entities":{}}""",
        )) {
            val res = validator.validate(
                parse(modelJson),
                userText = phrase,
                priorUserText = staleWhatIfReply,
                priorConversation = listOf(staleWhatIfReply),
                forceHindi = true,
            ) as Understanding.Clarify
            assertTrue("Expected full settlement prompt for $modelJson, got: ${res.question}", res.question.contains("29,000.00"))
            assertFalse("Must never leak stale ₹3,000.00 for $modelJson, got: ${res.question}", res.question.contains("3,000.00"))
            val settle = (validator.validate(res.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Propose).action as RecordRepaymentAction
            assertEquals(2_900_000L, settle.amountPaise)
        }
    }
}
