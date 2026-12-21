package com.daraza.app.ai

import com.daraza.app.ai.action.AddBorrowerAction
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.action.toInterpretation
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.KeywordIntent
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.error.getOrThrow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class IntentValidatorTest {
    private val ledger = FakeLedger()
    private lateinit var validator: IntentValidator

    @Before fun setUp() {
        ledger.borrower("b-rs", "Rahul Sharma", "+919800011111")
        ledger.borrower("b-rv", "Rahul Verma", "+919800022222")
        ledger.borrower("b-pd", "Priya Das")
        ledger.borrower("b-am", "Amit Roy")
        ledger.borrower("b-old", "Old Timer", archived = true)
        ledger.loan("l-rs", "b-rs", 5_000)
        ledger.loan("l-pd", "b-pd", 10_000)
        ledger.loan("l-am1", "b-am", 2_000, lending = "2027-01-10")
        ledger.loan("l-am2", "b-am", 8_000, lending = "2027-02-15")
        validator = IntentValidator(ledger, CountingIds())
    }

    private fun parse(json: String) = (IntentParser.parse(json) as ParseOutcome.Parsed).interpretation
    private suspend fun run(json: String) = validator.validate(parse(json))
    private fun Understanding.card() = ((this as Understanding.Propose).action).card

    // ------------------------------------------------------------------ create loan

    @Test fun `a complete loan request becomes a proposal with engine-computed figures`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED","date":"2027-03-01"}}""")
        val a = (u as Understanding.Propose).action as CreateLoanAction
        assertEquals("b-pd", a.borrowerId); assertEquals(500_000L, a.principalPaise); assertEquals("2", a.rate)
        assertEquals(InterestRatePeriod.MONTHLY, a.ratePeriod); assertEquals(LoanType.OPEN_ENDED, a.loanType)
        assertEquals(InterestCalculationType.SIMPLE, a.calculationType)
        val rows = a.card.rows.associate { it.label to it.value }
        assertEquals("₹5,000.00", rows["Amount lent"]); assertEquals("2% per month, simple", rows["Interest"])
        assertEquals("Open-ended", rows["Loan type"])
        // One month of 2% simple interest on ₹5,000 is ₹100: ₹5,100 owed. That comes from LoanEstimator, not from the model.
        assertTrue(rows.entries.any { it.key.startsWith("Owed on") && it.value == "₹5,100.00" })
    }

    @Test fun `a missing amount is asked for and never invented`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","interest_rate":2,"interest_period":"MONTHLY"},"missing_fields":[]}""")
        assertEquals("How much money would you like to lend Priya Das?", (u as Understanding.Clarify).question)
    }

    @Test fun `the model's own question is used when it asked about the same missing field`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das"},"missing_fields":["principal"],"clarification_question":"प्रिया को कितने पैसे देने हैं?"}""")
        assertEquals("प्रिया को कितने पैसे देने हैं?", (u as Understanding.Clarify).question)
    }

    @Test fun `the model cannot claim nothing is missing`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000},"missing_fields":[],"requires_confirmation":true}""")
        assertTrue((u as Understanding.Clarify).question.contains("interest rate"))
    }

    @Test fun `a rate without a period is clarified`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":3}}""")
        assertTrue((u as Understanding.Clarify).question.contains("per month"))
    }

    @Test fun `zero percent needs no period`() = runTest {
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":0,"loan_type":"OPEN_ENDED"}}""") is Understanding.Propose)
    }

    @Test fun `compound interest needs a compounding frequency`() = runTest {
        val e = """"borrower_name":"Priya Das","principal":1000,"interest_rate":2,"interest_period":"MONTHLY","interest_type":"COMPOUND","loan_type":"OPEN_ENDED""""
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$e}}""") is Understanding.Clarify)
        val ok = run("""{"intent":"CREATE_LOAN","entities":{$e,"compounding":"MONTHLY"}}""") as Understanding.Propose
        assertTrue((ok.action as CreateLoanAction).card.rows.any { it.value.contains("compounded monthly") })
    }

    @Test fun `invalid values are rejected before a proposal exists`() = runTest {
        val base = """"borrower_name":"Priya Das","interest_rate":2,"interest_period":"MONTHLY""""
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$base,"principal":0}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$base,"principal":-5}}""") is Understanding.Clarify) // unreadable amount -> ask again
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$base,"principal":1000,"currency":"USD"}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$base,"principal":1000,"date":"2027-04-01"}}""") is Understanding.Reject) // future
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{$base,"principal":1000,"date":"2027-02-01","maturity_date":"2027-01-01"}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":5000,"interest_period":"DAILY"}}""") is Understanding.Reject) // absurd rate
    }

    @Test fun `a due date makes the loan fixed term`() = runTest {
        val a = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","maturity_date":"2027-06-01"}}""") as Understanding.Propose).action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, a.loanType); assertEquals("2027-06-01", a.maturityDate)
    }

    // ------------------------------------------------------------------ people

    @Test fun `an unknown borrower becomes a new-borrower proposal that says so`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Zubin","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""")
        val a = (u as Understanding.Propose).action as CreateLoanAction
        assertEquals(null, a.borrowerId); assertEquals("Zubin", a.newBorrowerName)
        assertTrue(a.card.notes.single().contains("new borrower")); assertTrue(a.card.rows.first().value.contains("(new)"))
    }

    @Test fun `two matching borrowers always produce a question with both options`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertTrue(u.choices[0].label.contains("Rahul Sharma") && u.choices[0].label.contains("…1111"))
        assertTrue(u.choices[1].label.contains("Rahul Verma"))
        // picking one resolves locally and now yields a proposal for exactly that person
        val picked = validator.validate(u.choices[1].interpretation) as Understanding.Propose
        assertEquals("b-rv", (picked.action as CreateLoanAction).borrowerId)
    }

    @Test fun `a near-miss spelling asks did you mean and offers a new borrower`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priyaa Das","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertTrue(u.choices.last().label.startsWith("No, add"))
        val newOne = validator.validate(u.choices.last().interpretation) as Understanding.Propose
        assertEquals("Priyaa Das", (newOne.action as CreateLoanAction).newBorrowerName)
    }

    @Test fun `archived borrowers are not offered for new loans`() = runTest {
        val a = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Old Timer","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Propose).action as CreateLoanAction
        assertEquals("Old Timer", a.newBorrowerName)
    }

    @Test fun `add borrower and the duplicate-name warning`() = runTest {
        val a = (run("""{"intent":"ADD_BORROWER","entities":{"borrower_name":"Meera","phone_number":"+919811122233"}}""") as Understanding.Propose).action as AddBorrowerAction
        assertEquals("Meera", a.name); assertTrue(a.card.notes.isEmpty())
        val dup = (run("""{"intent":"ADD_BORROWER","entities":{"borrower_name":"priya das"}}""") as Understanding.Propose).action
        assertTrue(dup.card.notes.single().contains("already have"))
        assertTrue(run("""{"intent":"ADD_BORROWER"}""") is Understanding.Clarify)
    }

    // ------------------------------------------------------------------ repayment

    @Test fun `repayment for one open loan previews the real allocation`() = runTest {
        val askBasis = run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":2000}}""") as Understanding.Clarify
        assertTrue(askBasis.choices[0].label.contains("Remaining balance"))
        assertTrue(askBasis.choices[1].label.contains("Full original amount"))
        val a = (validator.validate(askBasis.choices[0].interpretation) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("l-rs", a.loanId); assertEquals(200_000L, a.amountPaise); assertEquals("2027-03-01", a.date)
        val rows = a.card.rows.associate { it.label to it.value }
        // ₹100 interest has accrued (2% x 1 month on ₹5,000): interest-first allocation sends ₹100 to interest and ₹1,900 to principal.
        assertEquals("₹100.00", rows["Goes to interest"]); assertEquals("₹1,900.00", rows["Goes to principal"]); assertEquals("₹3,100.00", rows["Still owed afterwards"])
        val engine = LoanBalanceCalculator.calculate(ledger.snapshots.first { it.loan.id == "l-rs" }, ledger.today).getOrThrow()
        assertEquals(510_000L, engine.totalOutstanding.paise)
    }

    @Test fun `several open loans are never chosen silently`() = runTest {
        val u = run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Amit Roy","amount":500}}""") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertTrue(u.choices[0].label.contains("₹2,000.00")); assertTrue(u.choices[1].label.contains("₹8,000.00"))
        val askBasis = validator.validate(u.choices[1].interpretation) as Understanding.Clarify
        val chosen = validator.validate(askBasis.choices[0].interpretation) as Understanding.Propose
        assertEquals("l-am2", (chosen.action as RecordRepaymentAction).loanId)
    }

    @Test fun `repayment problems are explained and rejected`() = runTest {
        val over = run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":99999}}""") as Understanding.Reject
        assertTrue(over.text.contains("more than") && over.text.contains("₹5,100.00"))
        assertTrue(run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":100,"date":"2027-03-05"}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Nobody Here","amount":100}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma"}}""") is Understanding.Clarify)
        assertTrue(run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":0}}""") is Understanding.Reject)
        assertTrue(run("""{"intent":"RECORD_REPAYMENT","entities":{"amount":100}}""") is Understanding.Clarify)
    }

    @Test fun `a borrower with no open loans has nothing to repay`() = runTest {
        ledger.borrower("b-new", "Fresh Face")
        assertTrue((run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Fresh Face","amount":100}}""") as Understanding.Reject).text.contains("no open loans"))
    }

    @Test fun `a repayment that clears the loan says so`() = runTest {
        val a = (run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":5100}}""") as Understanding.Propose).action
        assertEquals("This pays the loan off in full.", a.card.notes.single())
    }

    // ------------------------------------------------------------------ queries and conversational intents

    @Test fun `read-only intents map to queries and never to proposals`() = runTest {
        assertEquals(LedgerQuery.TotalLent, (run("""{"intent":"GET_TOTAL_LENT"}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.Overdue, (run("""{"intent":"GET_OVERDUE_LOANS"}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.TopBorrowers, (run("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"focus":"TOP_BORROWER"}}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.Outstanding(null), (run("""{"intent":"GET_OUTSTANDING_BALANCE"}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.Outstanding("b-rs"), (run("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul Sharma"}}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.ActiveBorrowerCount, (run("""{"intent":"GET_BORROWER_DETAILS","entities":{"focus":"ACTIVE_BORROWER_COUNT"}}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.Interest(com.daraza.app.ai.intent.TimePeriod.THIS_MONTH), (run("""{"intent":"GET_INTEREST_SUMMARY","entities":{"time_period":"THIS_MONTH"}}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.RepaymentHistory("b-pd"), (run("""{"intent":"GET_REPAYMENT_HISTORY","entities":{"borrower_name":"Priya"}}""") as Understanding.Query).query)
        assertEquals(LedgerQuery.ExplainInterest("l-pd"), (run("""{"intent":"EXPLAIN_INTEREST","entities":{"borrower_name":"Priya"}}""") as Understanding.Query).query)
        assertTrue(run("""{"intent":"GET_REPAYMENT_HISTORY"}""") is Understanding.Clarify)
        assertTrue(run("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Ghost"}}""") is Understanding.Reject)
    }

    @Test fun `explaining interest for a borrower with several loans asks which`() = runTest {
        assertEquals(2, (run("""{"intent":"EXPLAIN_INTEREST","entities":{"borrower_name":"Amit Roy"}}""") as Understanding.Clarify).choices.size)
    }

    @Test fun `general and unknown intents answer without touching data`() = runTest {
        assertEquals("Simple interest is charged only on the principal.", (run("""{"intent":"GENERAL_QUESTION","reply":"Simple interest is charged only on the principal."}""") as Understanding.Reply).text)
        assertTrue(run("""{"intent":"UNKNOWN_INTENT"}""") is Understanding.Reply)
        assertTrue(run("""{"intent":"CLARIFICATION_REQUIRED"}""") is Understanding.Clarify)
    }

    // ------------------------------------------------------------------ proposals

    @Test fun `every proposal has its own id`() = runTest {
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":1,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""
        val a = (run(json) as Understanding.Propose).action.id
        val b = (run(json) as Understanding.Propose).action.id
        assertNotEquals(a, b)
    }

    @Test fun `editing a proposal re-validates everything and yields a new proposal`() = runTest {
        val first = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Propose).action as CreateLoanAction
        val edited = first.toInterpretation().let { it.copy(entities = it.entities.copy(principalPaise = 750_000, rate = "3")) }
        val second = (validator.validate(edited) as Understanding.Propose).action as CreateLoanAction
        assertNotEquals(first.id, second.id); assertEquals(750_000L, second.principalPaise); assertEquals("3", second.rate); assertEquals("b-pd", second.borrowerId)
        // an invalid edit is rejected, not stored
        assertTrue(validator.validate(edited.copy(entities = edited.entities.copy(principalPaise = 0))) is Understanding.Reject)
    }

    @Test fun `editing a repayment keeps the chosen loan`() = runTest {
        val pickLoan = run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Amit Roy","amount":500}}""") as Understanding.Clarify
        val pickBasis = validator.validate(pickLoan.choices[0].interpretation) as Understanding.Clarify
        val first = (validator.validate(pickBasis.choices[0].interpretation) as Understanding.Propose).action as RecordRepaymentAction
        val second = (validator.validate(first.toInterpretation().let { it.copy(entities = it.entities.copy(amountPaise = 70_000)) }) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("l-am1", second.loanId); assertEquals(70_000L, second.amountPaise)
    }

    @Test fun `actions survive serialisation for storage in the conversation`() = runTest {
        val a = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Zubin","principal":1234.5,"interest_rate":1.5,"interest_period":"WEEKLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Propose).action
        assertEquals(a, com.daraza.app.ai.action.ActionCodec.decode(com.daraza.app.ai.action.ActionCodec.encode(a)))
        val r = (run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Priya Das","amount":10,"interest_basis":"REMAINING_PRINCIPAL"}}""") as Understanding.Propose).action
        assertEquals(r, com.daraza.app.ai.action.ActionCodec.decode(com.daraza.app.ai.action.ActionCodec.encode(r)))
        assertEquals(null, com.daraza.app.ai.action.ActionCodec.decode("garbage"))
    }

    @Test fun `Interpretation round trips as a choice payload`() {
        val i = Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "x", amountPaise = 5), resolvedLoanId = "l")
        assertFalse(i == i.copy(resolvedLoanId = null))
    }

    // ------------------------------------------------------------------ editing vs creating a loan

    @Test fun `matching open loan or edit wording asks to edit existing loan or create new loan`() = runTest {
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul Sharma","principal":5000,"interest_rate":5,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED","date":"2027-02-01"}}"""
        val u = validator.validate(parse(json), "इंटरेस्ट को 5% कर दो") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertEquals("Edit existing loan", u.choices[0].label)
        assertEquals("Create a new loan", u.choices[1].label)

        // Picking "Edit existing loan" validates an EditLoanAction targeting l-rs going forward
        val edit = (validator.validate(u.choices[0].interpretation, "इंटरेस्ट को 5% कर दो") as Understanding.Propose).action as EditLoanAction
        assertEquals("l-rs", edit.loanId)
        assertEquals("2", edit.currentRate)
        assertEquals("5", edit.newRate)
        assertEquals(ledger.today.toString(), edit.rateEffectiveDate)
        assertEquals("Edit this loan?", edit.card.title)
        assertEquals(edit, com.daraza.app.ai.action.ActionCodec.decode(com.daraza.app.ai.action.ActionCodec.encode(edit)))

        // Editing the EditLoanAction proposal re-validates from scratch
        val reEdited = (validator.validate(edit.toInterpretation().let { it.copy(entities = it.entities.copy(rate = "6")) }) as Understanding.Propose).action as EditLoanAction
        assertEquals("6", reEdited.newRate)
        assertEquals("l-rs", reEdited.loanId)

        // Picking "Create a new loan" proposes CreateLoanAction instead
        val create = (validator.validate(u.choices[1].interpretation, "इंटरेस्ट को 5% कर दो") as Understanding.Propose).action as CreateLoanAction
        assertEquals("b-rs", create.borrowerId)
        assertEquals("5", create.rate)
    }

    @Test fun `edit cue with different amount asks before creating while explicit new loan skips choice`() = runTest {
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul Sharma","principal":6000,"interest_rate":3,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""
        val clarify = validator.validate(parse(json), "Change Rahul Sharma's loan to 6000 at 3%")
        assertTrue(clarify is Understanding.Clarify)
        assertEquals("Edit existing loan", (clarify as Understanding.Clarify).choices[0].label)

        val directCreate = validator.validate(parse(json), "Create a new loan for Rahul Sharma of 6000 at 3% monthly")
        assertTrue(directCreate is Understanding.Propose)
        assertTrue((directCreate as Understanding.Propose).action is CreateLoanAction)
    }

    @Test fun `explicit EDIT_LOAN enforces financial history lock and same-day effective date`() = runTest {
        // Edit principal on l-rs when there is no financial history
        val principalOnly = (validator.validate(Interpretation(IntentType.EDIT_LOAN, Entities(borrowerName = "Rahul Sharma", principalPaise = 700_000L), resolvedBorrowerId = "b-rs", resolvedLoanId = "l-rs")) as Understanding.Propose).action as EditLoanAction
        assertTrue(principalOnly.termsEditable)
        assertEquals(700_000L, principalOnly.newPrincipalPaise)
        assertEquals(null, principalOnly.newRate)

        // Add a repayment to l-hist so terms become locked, while rate changes remain allowed
        ledger.loan("l-hist", "b-pd", 12_000, lending = "2027-02-01", repayments = listOf(com.daraza.app.finance.Fx.repayment("r-h", "2027-02-20", 0, com.daraza.app.finance.Fx.rs(1_000))))
        val principalAttempt = validator.validate(Interpretation(IntentType.EDIT_LOAN, Entities(borrowerName = "Priya Das", principalPaise = 1_500_000L), resolvedBorrowerId = "b-pd", resolvedLoanId = "l-hist"))
        assertTrue(principalAttempt is Understanding.Reject)

        val rateAttempt = (validator.validate(Interpretation(IntentType.EDIT_LOAN, Entities(borrowerName = "Priya Das", rate = "4"), resolvedBorrowerId = "b-pd", resolvedLoanId = "l-hist")) as Understanding.Propose).action as EditLoanAction
        assertFalse(rateAttempt.termsEditable)
        assertEquals("4", rateAttempt.newRate)

        // Same-day loan: next rate must start on tomorrow (lendingDate + 1)
        ledger.loan("l-today", "b-rs", 3_000, lending = ledger.today.toString(), rate = "4")
        val sameDayEdit = (validator.validate(Interpretation(IntentType.EDIT_LOAN, Entities(borrowerName = "Rahul Sharma", rate = "5", date = ledger.today.toString()), resolvedBorrowerId = "b-rs", resolvedLoanId = "l-today")) as Understanding.Propose).action as EditLoanAction
        assertEquals(ledger.today.plusDays(1).toString(), sameDayEdit.rateEffectiveDate)
        assertEquals("5", sameDayEdit.newRate)
    }

    @Test fun `future total and interest queries clear stale borrower carryover and parse month from text`() = runTest {
        // Stale borrower_name from prior turn + omitted date/month -> cleared to portfolio-wide and projected to 30 Jun 2027
        val totalJson = """{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul Sharma"}}"""
        val qTotal = (validator.validate(parse(totalJson), "how much money I'll get in total by June 2027") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals(null, qTotal.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 6, 30), qTotal.asOfDate)

        // When borrower IS explicitly named in the message, borrower filter is preserved
        val rahulTotal = (validator.validate(parse(totalJson), "how much will Rahul Sharma owe by June 2027") as Understanding.Query).query as LedgerQuery.Outstanding
        assertEquals("b-rs", rahulTotal.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 6, 30), rahulTotal.asOfDate)

        // Interest projection query with "till june 2027 how much will i earn"
        val intJson = """{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma"}}"""
        val qInt = (validator.validate(parse(intJson), "till june 2027 how much will i earn") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals(null, qInt.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 6, 30), qInt.asOfDate)

        // Explicit month in user text overrides a stale/example date copied by a local model
        val copiedWrongDate = """{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma","month":"2027-03","date":"2027-03-31"}}"""
        val qJan = (validator.validate(parse(copiedWrongDate), "Mujhe Rahul se January 2027 Tak kitna byaaj milega") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-rs", qJan.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 1, 31), qJan.asOfDate)

        // Misclassified GET_MONTHLY_SUMMARY with omitted borrower_name still recovers explicit borrower + Feb 2027 interest projection
        val wrongMonthly = """{"intent":"GET_MONTHLY_SUMMARY","entities":{}}"""
        val qFebPriya = (validator.validate(parse(wrongMonthly), "maine pucha February 2027 Tak kitna byaaj milega Mujhe Priya se") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-pd", qFebPriya.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 2, 28), qFebPriya.asOfDate)

        // When the omitted borrower matches multiple active borrowers ("Rahul"), it disambiguates instead of dropping the filter
        val clarifyRahul = validator.validate(parse(wrongMonthly), "maine pucha February 2027 Tak kitna byaaj milega Mujhe Rahul se") as Understanding.Clarify
        assertEquals(2, clarifyRahul.choices.size)
        val qFebRahul = (validator.validate(clarifyRahul.choices[0].interpretation, "maine pucha February 2027 Tak kitna byaaj milega Mujhe Rahul se") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-rs", qFebRahul.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 2, 28), qFebRahul.asOfDate)

        // Short follow-up ("what about February then") inherits year 2027, interest topic, and borrower from prior turn
        val followUpPriya = (validator.validate(
            parse("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"month":"2027-02"}}"""),
            "what about February then",
            priorUserText = "I asked how much interest I will gain from Priya in March 2027",
        ) as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-pd", followUpPriya.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 2, 28), followUpPriya.asOfDate)

        // Two named borrowers combined ("Priya Das and Amit Roy") must compute ONLY those two, not unrelated borrowers
        val multiJson = """{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Priya Das","month":"2027-05"}}"""
        val qMulti = (validator.validate(parse(multiJson), "what about Priya and Amit interest in May Combined") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals(null, qMulti.borrowerId)
        assertEquals(listOf("b-pd", "b-am"), qMulti.borrowerIds)
        assertEquals(java.time.LocalDate.of(2027, 5, 31), qMulti.asOfDate)

        // Spoken "Lakshmi" when ledger has "Laxmi" must ask "Did you mean Laxmi?", and replying "Laxmi" recovers the query
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        val fuzzyAsk = validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Lakshmi","month":"2027-03"}}"""),
            "Lakshmi Se Mujhe kitna byaaj milega March 2027 Tak",
        ) as Understanding.Clarify
        assertTrue(fuzzyAsk.question.contains("Lakshmi"))
        assertTrue(fuzzyAsk.question.contains("Laxmi"))
        assertEquals(1, fuzzyAsk.choices.size)

        val followUpCorrection = (validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Lakshmi","month":"2027-03"}}"""),
            "Laxmi",
            priorUserText = "Lakshmi Se Mujhe kitna byaaj milega March 2027 Tak",
        ) as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-lx", followUpCorrection.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 3, 31), followUpCorrection.asOfDate)

        // Even if the model carries over a stale prior borrower ("Rahul Sharma"), speaking "Lakshmi" clears the stale name and asks about "Laxmi"
        val staleCarryOver = validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma","month":"2027-03"}}"""),
            "Lakshmi Se Mujhe kitna byaaj milega March 2027 Tak",
        ) as Understanding.Clarify
        assertTrue(staleCarryOver.question.contains("Lakshmi"))
        assertTrue(staleCarryOver.question.contains("Laxmi"))

        // Asking "When did Laxmi took loan from me?" recovers Laxmi's loan details even if small local model returns GET_MONTHLY_SUMMARY / GET_TOTAL_LENT / GET_BORROWER_DETAILS / UNKNOWN_INTENT
        for (misclassified in listOf(
            """{"intent":"GET_MONTHLY_SUMMARY","entities":{"month":"2026-12"}}""",
            """{"intent":"GET_TOTAL_LENT","entities":{}}""",
            """{"intent":"GET_BORROWER_DETAILS","entities":{"borrower_name":"Laxmi"}}""",
            """{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Laxmi"}}""",
            """{"intent":"UNKNOWN_INTENT","reply":"Not sure"}""",
        )) {
            val q = (validator.validate(parse(misclassified), "When did Laxmi took loan from me?") as Understanding.Query).query
            assertEquals("Expected LoanDetails for $misclassified", LedgerQuery.LoanDetails("b-lx"), q)
        }

        // Genuine monthly summary with no named borrower still runs Monthly
        val genuineMonthly = (validator.validate(
            parse("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"month":"2026-12"}}"""),
            "Show me the monthly summary for December 2026",
        ) as Understanding.Query).query
        assertEquals(LedgerQuery.Monthly(java.time.YearMonth.of(2026, 12)), genuineMonthly)

        // Spoken Devanagari Hindi + English loan-date question matches English borrower "Laxmi" too
        val hindiLoanDate = (validator.validate(
            parse("""{"intent":"GET_MONTHLY_SUMMARY","entities":{}}"""),
            "लक्ष्मी ने कब loan लिया?",
        ) as Understanding.Query).query
        assertEquals(LedgerQuery.LoanDetails("b-lx"), hindiLoanDate)
    }

    @Test fun `hindi repayment query matches english borrower name in ledger`() = runTest {
        ledger.borrower("b-r", "Rahul")
        ledger.loan("l-r", "b-r", 30_000, rate = "4")
        val clarifyBasis = validator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल शर्मा","amount":2000}}"""),
            "राहुल शर्मा ने मुझे ₹2000 लौटा दिए",
        ) as Understanding.Clarify
        assertEquals(2, clarifyBasis.choices.size)
        val repay = validator.validate(clarifyBasis.choices[0].interpretation) as Understanding.Propose
        val action = repay.action as RecordRepaymentAction
        assertEquals("l-rs", action.loanId)
        assertEquals("Rahul Sharma", action.borrowerName)
    }

    @Test fun `cross script loan asks whether to use existing borrower or add a new one`() = runTest {
        val clarify = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"राहुल शर्मा","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""),
            "राहुल शर्मा को 5000 दिए",
        ) as Understanding.Clarify
        assertEquals(2, clarify.choices.size)
        assertTrue(clarify.choices[0].label.contains("Rahul Sharma"))
        assertTrue(clarify.choices[1].label.contains("new borrower"))

        val existing = (validator.validate(clarify.choices[0].interpretation) as Understanding.Propose).action as CreateLoanAction
        assertEquals("b-rs", existing.borrowerId)

        val newBorrower = (validator.validate(clarify.choices[1].interpretation) as Understanding.Propose).action as CreateLoanAction
        assertEquals(null, newBorrower.borrowerId)
        assertEquals("राहुल शर्मा", newBorrower.newBorrowerName)
    }

    @Test fun `hindi mode translates confirmation cards and query answers`() = runTest {
        val hiValidator = IntentValidator(ledger, CountingIds()) { true }
        val clarifyBasis = hiValidator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल शर्मा","amount":2000}}"""),
            "राहुल शर्मा ने मुझे ₹2000 लौटा दिए",
        ) as Understanding.Clarify
        val u = hiValidator.validate(clarifyBasis.choices[0].interpretation) as Understanding.Propose
        assertEquals("यह भुगतान दर्ज करें?", u.action.card.title)
        assertEquals(listOf("उधारकर्ता", "कर्ज़", "प्राप्त भुगतान", "तारीख", "ब्याज में जाएगा", "मूलधन में जाएगा", "इसके बाद बकाया"), u.action.card.rows.map { it.label })

        val q = LedgerQueryService(ledger) { true }
        val ans = q.answer(LedgerQuery.Outstanding("b-rs"))
        assertEquals("Rahul Sharma पर बकाया", ans.title)
        assertTrue(ans.lines.any { it.label.contains("राहुल") || it.label.contains("बकाया") })

        assertEquals("प्रारूप", AiStrings.loanStatusLabel(com.daraza.app.domain.model.LoanStatus.DRAFT, true))
        assertEquals(
            "यह उधारकर्ता संग्रहीत है।",
            AiStrings.domainError(com.daraza.app.domain.error.DomainError.BorrowerArchived("b-rs"), true),
        )
        ledger.borrower("b-mr", "Meera")
        val forcedProp = (validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Meera","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2027-06-01"}}"""),
            "मैंने Meera को 5000 दिए 2% प्रति माह नियत अवधि 1 जून 2027 तक",
            forceHindi = true,
        ) as Understanding.Propose).action
        assertEquals("यह कर्ज़ बनाएँ?", forcedProp.card.title)
        assertTrue(forcedProp.card.rows.any { it.label == "कर्ज़ का प्रकार" && it.value == "नियत अवधि" })

        // Hindi month-before-day ("अक्टूबर 13 तारीख तक") overrides model's month-only "2027-10" (never turns into 31 Oct 2027).
        val oct13Query = (validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma","month":"2027-10"}}"""),
            "मुझे Rahul Sharma से कितना ब्याज मिलेगा अगर अक्टूबर 13 तारीख तक",
            forceHindi = true,
        ) as Understanding.Query).query as LedgerQuery.Interest
        assertEquals(java.time.LocalDate.of(2027, 10, 13), oct13Query.asOfDate)

        // Hindi ASR homophone "मुझे मैं 19 तारीख तक" resolves to 19 May 2027 instead of dropping the date to ALL_TIME.
        val may19Query = (validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma"}}"""),
            "मुझे मैं 19 तारीख तक Rahul Sharma से कितना ब्याज मिलेगा",
            forceHindi = true,
        ) as Understanding.Query).query as LedgerQuery.Interest
        assertEquals(java.time.LocalDate.of(2027, 5, 19), may19Query.asOfDate)
    }

    @Test fun `two-date what-if pays now and projects interest to target date`() = runTest {
        ledger.borrower("b-rk", "Rakesh")
        ledger.loan("l-rk", "b-rk", 30_000, lending = ledger.today.minusDays(4).toString(), rate = "4")

        val askBasis = validator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rakesh","amount":2000,"date":"2027-06-17"}}"""),
            "अगर Rakesh मुझे ₹2000 अभी दे दे और तो मुझे जून 17 तक कितना ब्याज मिलेगा",
            forceHindi = true,
        ) as Understanding.Clarify
        assertEquals(2, askBasis.choices.size)
        assertTrue(askBasis.question.contains("बकाया मूलधन") && askBasis.question.contains("पूरी मूल राशि"))

        val remQuery = (validator.validate(askBasis.choices[0].interpretation, forceHindi = true) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(ledger.today, remQuery.repaymentDate)
        assertEquals(java.time.LocalDate.of(2027, 6, 17), remQuery.projectionDate)
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.REMAINING_PRINCIPAL, remQuery.principalBasis)

        val fullQuery = (validator.validate(askBasis.choices[1].interpretation, forceHindi = true) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(ledger.today, fullQuery.repaymentDate)
        assertEquals(java.time.LocalDate.of(2027, 6, 17), fullQuery.projectionDate)
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.FULL_PRINCIPAL, fullQuery.principalBasis)

        val remAns = LedgerQueryService(ledger) { true }.answer(remQuery)
        val fullAns = LedgerQueryService(ledger) { true }.answer(fullQuery)
        assertTrue(remAns.lines.any { it.label.contains("17 जून 2027 तक कुल ब्याज") })
        assertTrue(remAns.lines.any { it.label.contains("17 जून 2027 तक ब्याज की बचत") })
        assertTrue(remAns.summary.contains("17 जून 2027 तक कुल ब्याज"))
        assertTrue(remAns.summary.contains("ब्याज की बचत"))
        assertFalse(fullAns.lines.any { it.label.contains("ब्याज की बचत") })
        assertTrue(fullAns.summary.contains("पूरी ₹30,000.00"))
        assertNotEquals(remAns.summary, fullAns.summary)
    }

    @Test fun `repayment statement misclassified as monthly summary with isi mahine asks date then remaining vs full basis`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2027-02-01", rate = "6")
        val askDate = validator.validate(
            parse("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"time_period":"THIS_MONTH"}}"""),
            "Laxmi Ne Mujhe ₹2000 Diye Hain ISI mahine ko",
        ) as Understanding.Clarify
        assertTrue("Expected date prompt: ${askDate.question}", askDate.question.contains("On which date") && askDate.question.contains("Laxmi") && askDate.question.contains("₹2,000.00"))
        assertTrue(askDate.choices.any { it.label.contains("Today") })

        val askBasis = validator.validate(askDate.choices[0].interpretation) as Understanding.Clarify
        assertEquals(2, askBasis.choices.size)
        assertTrue(askBasis.choices[0].label.contains("Remaining balance"))
        assertTrue(askBasis.choices[1].label.contains("Full original amount"))

        val proposal = (validator.validate(askBasis.choices[1].interpretation) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("l-lx", proposal.loanId)
        assertEquals(200_000L, proposal.amountPaise)
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.FULL_PRINCIPAL, proposal.principalBasis)
    }

    @Test fun `hypothetical partial repayment asks when returned and interest basis then simulates both rules`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2027-02-01", rate = "6")
        val initialLedgerRepayments = ledger.repayments("l-lx").size

        // Even when small local model misclassifies and copies $today as default date, hypothetical Hindi "क्या अगर..." must NOT save and MUST ask when returned!
        val askWhen = validator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"date":"2027-03-01"}}"""),
            "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो",
            priorUserText = "लक्ष्मी ने कब लोन लिया?",
            priorConversation = listOf("लक्ष्मी ने कब लोन लिया?"),
        ) as Understanding.Clarify
        assertTrue("Expected question asking when payment is made: ${askWhen.question}", askWhen.question.contains("Laxmi") && askWhen.question.contains("when"))
        assertTrue(askWhen.choices.any { it.label.contains("Today") })
        assertTrue(askWhen.choices.any { it.label.contains("In 1 month") })

        // Tapping "Today" -> partial reduction on interest-bearing loan -> asks remaining balance vs full original amount!
        val askBasis = validator.validate(askWhen.choices[0].interpretation) as Understanding.Clarify
        assertEquals(2, askBasis.choices.size)
        assertTrue(askBasis.choices[0].label.contains("Remaining balance"))
        assertTrue(askBasis.choices[1].label.contains("Full original amount"))

        val remainingSim = (validator.validate(askBasis.choices[0].interpretation) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals("l-lx", remainingSim.loanId)
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.REMAINING_PRINCIPAL, remainingSim.principalBasis)

        val fullSim = (validator.validate(askBasis.choices[1].interpretation) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.FULL_PRINCIPAL, fullSim.principalBasis)

        val remAns = LedgerQueryService(ledger).answer(remainingSim)
        val fullAns = LedgerQueryService(ledger).answer(fullSim)
        assertTrue(remAns.summary.contains("What-if preview") && remAns.summary.contains("saving"))
        assertTrue(fullAns.summary.contains("full ₹5,000.00"))
        assertNotEquals(remAns.summary, fullAns.summary)

        // Multi-turn follow-up typing "15 Apr 2027" carries Laxmi + ₹2,000 -> asks basis -> typing "full" resolves FULL_PRINCIPAL simulation
        val followUpAskBasis = validator.validate(
            parse("""{"intent":"GET_MONTHLY_SUMMARY","entities":{}}"""),
            "15 Apr 2027",
            priorUserText = askWhen.question,
            priorConversation = listOf(askWhen.question, "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो", "लक्ष्मी ने कब लोन लिया?"),
        ) as Understanding.Clarify
        assertTrue(followUpAskBasis.question.contains("15 Apr 2027"))
        val typedFull = (validator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            "full amount",
            priorUserText = followUpAskBasis.question,
            priorConversation = listOf(followUpAskBasis.question, "15 Apr 2027", askWhen.question, "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो"),
        ) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(java.time.LocalDate.of(2027, 4, 15), typedFull.repaymentDate)
        assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.FULL_PRINCIPAL, typedFull.principalBasis)
        assertEquals(initialLedgerRepayments, ledger.repayments("l-lx").size)
    }

    @Test fun `loan without loan type asks open-ended vs fixed-term and carries multi-turn text answers`() = runTest {
        val askType = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Sakshi","principal":20000,"interest_rate":3,"interest_period":"MONTHLY"}}"""),
            "I lent Sakshi 20000 rupees on 3% interest per month",
        ) as Understanding.Clarify
        assertTrue(askType.question.contains("open-ended or a fixed-term loan"))
        assertTrue(askType.choices.any { it.label.startsWith("Open-ended") })
        assertTrue(askType.choices.any { it.label.contains("3 months") })
        assertTrue(askType.choices.any { it.label.contains("6 months") })

        // Picking 6 months creates Fixed-term proposal directly
        val fixedSix = (validator.validate(askType.choices[2].interpretation) as Understanding.Propose).action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, fixedSix.loanType)
        assertEquals("2027-09-01", fixedSix.maturityDate)
        assertEquals("Sakshi", fixedSix.newBorrowerName)

        // Multi-turn typed reply "fixed loan" (even if LLM outputs UNKNOWN_INTENT) asks due date, then "first June 2027" proposes 2027-06-01
        val askDue = validator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            "fixed loan",
            priorUserText = askType.question,
            priorConversation = listOf(askType.question, "I lent Sakshi 20000 rupees on 3% interest per month"),
        ) as Understanding.Clarify
        assertTrue(askDue.question.contains("due for repayment"))
        val proposed = (validator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            "first June 2027",
            priorUserText = askDue.question,
            priorConversation = listOf(askDue.question, "fixed loan", askType.question, "I lent Sakshi 20000 rupees on 3% interest per month"),
        ) as Understanding.Propose).action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, proposed.loanType)
        assertEquals("2027-06-01", proposed.maturityDate)
        assertEquals(2_000_000L, proposed.principalPaise)
        assertEquals("3", proposed.rate)
    }

    @Test fun `lent with first June 2027 recovers fixed loan cleanly and unknown query asks create new`() = runTest {
        // Misclassified "i lent Sakshi 20000 rupees 3% interest and she will return it to me in first June 2027" asks rate period then creates Fixed-term 2027-06-01
        val askPeriod = validator.validate(
            parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Sakshi","date":"2027-06-01"}}"""),
            "i lent Sakshi 20000 rupees 3% interest and she will return it to me in first June 2027",
        ) as Understanding.Clarify
        assertTrue(askPeriod.question.contains("per month, per year"))
        val created = (validator.validate(askPeriod.choices[0].interpretation) as Understanding.Propose).action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, created.loanType)
        assertEquals("2027-06-01", created.maturityDate)
        assertEquals("Sakshi", created.newBorrowerName)

        // Unknown borrower in interactive query/repayment asks to create new borrower or loan rather than dead-ending
        val askCreateNew = validator.validate(
            parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Sakshi"}}"""),
            "How much does Sakshi owe?",
        ) as Understanding.Clarify
        assertTrue(askCreateNew.question.contains("couldn't find"))
        assertTrue(askCreateNew.choices.any { it.label.contains("Create a new loan") })
        assertTrue(askCreateNew.choices.any { it.label.contains("Add \"Sakshi\" as a new borrower") })
    }

    @Test fun `pending proposal question and general question never echo user text`() = runTest {
        val pending = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Sakshi","principal":20000,"interest_rate":3,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""") as Understanding.Propose).action as CreateLoanAction
        val echoQuestion = "is this loan open ended or a fixed loan"
        val res = validator.validate(
            parse("""{"intent":"CLARIFICATION_REQUIRED","clarification_question":"Is this loan open-ended or a fixed loan?"}"""),
            echoQuestion,
            pendingProposal = pending,
        ) as Understanding.Clarify
        assertTrue(res.question.contains("Open-ended") && res.question.contains("Sakshi"))
        assertFalse(res.question.equals("Is this loan open-ended or a fixed loan?", ignoreCase = true))

        // Tapping a choice resolves deterministically even when echoQuestion + pendingProposal are still present
        val switched = validator.validate(
            res.choices[2].interpretation,
            userText = echoQuestion,
            pendingProposal = pending,
            fromChoice = true,
        ) as Understanding.Propose
        assertEquals(LoanType.FIXED_TERM, (switched.action as CreateLoanAction).loanType)

        // Without pending proposal: conceptual echo also gets real answer instead of parroting user
        val concept = validator.validate(
            parse("""{"intent":"GENERAL_QUESTION","reply":"is this loan open ended or a fixed loan"}"""),
            echoQuestion,
        ) as Understanding.Reply
        assertTrue(concept.text.contains("Open-ended") && concept.text.contains("Fixed-term"))
    }

    @Test fun `projected summary mentioning fixed-term due date repayment does not hijack follow-up earning query into what-if`() = runTest {
        val priorAnswer = "By 30 Jun 2028, ₹44,210.00 is projected across 2 open loans (₹35,000.00 principal + ₹9,210.00 interest, assuming no repayments before then). If fixed-term loan(s) are repaid on their due date, the total is ₹39,570.00."
        val res = validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul Sharma","month":"2028-06"}}"""),
            userText = "till June 2028 how much will i earn",
            priorUserText = "how much money I'll get in total by June 2028",
            priorConversation = listOf(priorAnswer, "how much money I'll get in total by June 2028"),
        ) as Understanding.Query
        val q = res.query as LedgerQuery.Interest
        assertEquals(null, q.borrowerId)
        assertEquals(java.time.LocalDate.of(2028, 6, 30), q.asOfDate)
    }

    @Test fun `hinglish and hindi day words resolve to exact day instead of month end`() = runTest {
        val raw = "Maine Riya ko ₹20000 Udhar 18% byaaj per aur vah mujhe lautaye ek November 2027 ko"
        val askPeriod = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":20000,"interest_rate":18,"loan_type":"FIXED_TERM"}}"""),
            userText = raw,
        ) as Understanding.Clarify
        val prop = validator.validate(
            askPeriod.choices[0].interpretation,
            userText = raw,
            fromChoice = true,
        ) as Understanding.Propose
        val loan = prop.action as CreateLoanAction
        assertEquals(LoanType.FIXED_TERM, loan.loanType)
        assertEquals("2027-11-01", loan.maturityDate)

        // Hindi word date + bare month check
        val pehli = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM"}}"""),
            userText = "Riya ko 5000 2% pehli June 2027 ko wapas karegi",
        ) as Understanding.Propose
        assertEquals("2027-06-01", (pehli.action as CreateLoanAction).maturityDate)

        val hindiWord = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM"}}"""),
            userText = "रिया को 5000 2% पर एक नवंबर 2027 को लौटाएगी",
        ) as Understanding.Propose
        assertEquals("2027-11-01", (hindiWord.action as CreateLoanAction).maturityDate)

        // Verb "kar do November 2027" does not confuse auxiliary "do" with day 2
        val verbDo = validator.validate(
            parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{}}"""),
            userText = "total bata do November 2027",
        ) as Understanding.Query
        assertEquals(java.time.LocalDate.of(2027, 11, 30), (verbDo.query as LedgerQuery.Outstanding).asOfDate)

        // Month-first ("November 1, 2027"), Indian DMY numeric ("01/11/2027"), Devanagari digits & word durations ("six months", "ek saal")
        val monthFirst = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM"}}"""),
            userText = "Riya will return on November 1, 2027",
        ) as Understanding.Propose
        assertEquals("2027-11-01", (monthFirst.action as CreateLoanAction).maturityDate)

        val numericDmy = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM"}}"""),
            userText = "Riya 5000 at 2% monthly due 01/11/2027",
        ) as Understanding.Propose
        assertEquals("2027-11-01", (numericDmy.action as CreateLoanAction).maturityDate)

        val devDigits = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"FIXED_TERM"}}"""),
            userText = "रिया को ५००० दिए २% माह पर १ नवंबर २०२७ को वापस",
        ) as Understanding.Propose
        assertEquals("2027-11-01", (devDigits.action as CreateLoanAction).maturityDate)

        val wordDuration = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY"}}"""),
            userText = "Lent Riya 5000 at 2% monthly for six months",
        ) as Understanding.Propose
        assertEquals(ledger.today.plusMonths(6).toString(), (wordDuration.action as CreateLoanAction).maturityDate)

        // Lakh and larger Hinglish word amounts + "may" modal verb safety
        val lakhLoan = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","loan_type":"OPEN_ENDED","interest_rate":0}}"""),
            userText = "Maine Riya ko 2.5 lakh diye bina byaaj open ended",
        ) as Understanding.Propose
        assertEquals(25_000_000L, (lakhLoan.action as CreateLoanAction).principalPaise)

        val modalMay = validator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Priya Das","amount":1000}}"""),
            userText = "what if someone may pay 1000 later",
        ) as Understanding.Clarify
        assertTrue(modalMay.question.contains("when would the payment be made", ignoreCase = true))

        // Hallucinated FIXED_TERM + maturity_date are cleared when user neither stated a date/duration nor "fixed";
        // "10% byaaj per aur mahine" also resolves directly as MONTHLY without asking period again.
        val rekhaAsk = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rekha","principal":10000,"interest_rate":10,"loan_type":"FIXED_TERM","maturity_date":"2027-11-02"}}"""),
            userText = "Maine Rekha ko ₹10000 Udhar Diye 10% byaaj per aur mahine",
        ) as Understanding.Clarify
        assertTrue(rekhaAsk.question.contains("open-ended or a fixed-term", ignoreCase = true))
        val openChoice = rekhaAsk.choices.first().interpretation
        val rekhaOpen = validator.validate(openChoice) as Understanding.Propose
        val rekhaAction = rekhaOpen.action as CreateLoanAction
        assertEquals(InterestRatePeriod.MONTHLY, rekhaAction.ratePeriod)
        assertEquals(LoanType.OPEN_ENDED, rekhaAction.loanType)
        assertEquals(null, rekhaAction.maturityDate)

        // Definitional questions ("what is simple interest?") are left as GENERAL_QUESTION, not hijacked into ledger interest summaries.
        assertEquals(null, KeywordIntent.interpret("what is simple interest?"))
        assertEquals(null, KeywordIntent.interpret("साधारण ब्याज क्या है?"))
        assertEquals(IntentType.GET_INTEREST_SUMMARY, KeywordIntent.interpret("what is my total interest?")?.intent)

        // EditLoanAction.toInterpretation preserves clearMaturityDate -> OPEN_ENDED
        val clearedEdit = EditLoanAction(
            id = "e1",
            loanId = "l-pd",
            borrowerId = "b-pd",
            borrowerName = "Priya Das",
            expectedVersion = 1L,
            lendingDate = "2027-01-01",
            termsEditable = true,
            currentPrincipalPaise = 10_000_00L,
            currentLoanType = LoanType.FIXED_TERM,
            currentMaturityDate = "2028-06-01",
            currentRate = "2",
            currentRatePeriod = InterestRatePeriod.MONTHLY,
            card = com.daraza.app.ai.action.ConfirmationCard("Edit?", emptyList()),
            clearMaturityDate = true,
        ).toInterpretation()
        assertEquals(LoanType.OPEN_ENDED, clearedEdit.entities.loanType)
        assertEquals(null, clearedEdit.entities.maturityDate)
    }

    @Test fun `standalone lending sentence drops unrelated stale borrower from old chat and parses word rate`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        val askPeriod = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Meena Lakshmi","principal":2000,"interest_rate":1}}"""),
            userText = "Maine Rekha ko ek percent byaaj per ₹2000 Udhar diye aur vah mujhe lautayegi ek August 2027 ko",
            priorUserText = "No user named Meena Lakshmi found.",
            priorConversation = listOf("No user named \"Meena Lakshmi\" found. Did you mean Laxmi?", "Meena Lakshmi ne 500 diye"),
        ) as Understanding.Clarify
        assertTrue(askPeriod.question.contains("1%"))
        val proposed = validator.validate(askPeriod.choices[0].interpretation) as Understanding.Propose
        val created = proposed.action as CreateLoanAction
        assertEquals("Rekha", created.borrowerName)
        assertEquals("Rekha", created.newBorrowerName)
        assertEquals(null, created.borrowerId)
        assertEquals(200_000L, created.principalPaise)
        assertEquals("1", created.rate)
        assertEquals(LoanType.FIXED_TERM, created.loanType)
        assertEquals("2027-08-01", created.maturityDate)
    }

    @Test fun `principal balance question after an 18 percent rate clarification never restarts loan creation`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        val res = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":20000,"interest_rate":18}}"""),
            userText = "how much principal amount will I get from Laxmi",
            priorUserText = "Is that 18% per month, per year, per week or per day?",
            priorConversation = listOf("Is that 18% per month, per year, per week or per day?", "Maine Riya ko 20000 udhar 18% byaaj per"),
        ) as Understanding.Query
        val q = res.query as LedgerQuery.Outstanding
        assertEquals("b-lx", q.borrowerId)
    }

    @Test fun `what about all and what about from all borrowers expand scope to all borrowers and keep prior topic`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        val priorAns = "By 30 Jun 2027, you will earn ₹2,090.00 in interest from Laxmi."

        val allRes = validator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Laxmi","date":"2027-06-30"}}"""),
            userText = "what about all",
            priorUserText = "By 30 Jun 2027 how much interest from Laxmi?",
            priorConversation = listOf(priorAns, "By 30 Jun 2027 how much interest from Laxmi?"),
        ) as Understanding.Query
        val q1 = allRes.query as LedgerQuery.Interest
        assertEquals(null, q1.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 6, 30), q1.asOfDate)

        // Multi-hop follow-up misclassified by small model as RECORD_REPAYMENT must keep prior interest topic + June 2027 date for ALL borrowers.
        val allBorrowersRes = validator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Laxmi"}}"""),
            userText = "what about from all borrowers",
            priorUserText = "what about all",
            priorConversation = listOf(priorAns, "what about all", priorAns, "By 30 Jun 2027 how much interest from Laxmi?"),
        ) as Understanding.Query
        val q2 = allBorrowersRes.query as LedgerQuery.Interest
        assertEquals(null, q2.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 6, 30), q2.asOfDate)
    }

    @Test fun `took from me and next month first day create loan even if model guessed interest summary`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21)).apply {
            borrower("b-rs", "Rahul Sharma", "+919800011111")
            borrower("b-rv", "Rahul Verma", "+919800022222")
            borrower("b-am", "Amit Roy")
            loan("l-rs", "b-rs", 5_000, lending = "2026-12-01")
        }
        val decValidator = IntentValidator(decLedger, CountingIds())
        val phrase = "Munch took 2000 rupees from me at 5% interest and he will return it on the next month first day"

        // Even if a small model misclassifies into GET_INTEREST_SUMMARY or ADD_BORROWER, validator proposes CREATE_LOAN with exact due date.
        for (wrongJson in listOf(
            """{"intent":"GET_INTEREST_SUMMARY","entities":{}}""",
            """{"intent":"ADD_BORROWER","entities":{"borrower_name":"Munch"}}""",
            """{"intent":"UNKNOWN_INTENT","entities":{}}""",
        )) {
            val clarify = decValidator.validate(parse(wrongJson), userText = phrase) as Understanding.Clarify
            assertTrue(clarify.question.contains("5%"))
            val action = (decValidator.validate(clarify.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
            assertEquals("Munch", action.borrowerName)
            assertEquals(200_000L, action.principalPaise)
            assertEquals("5", action.rate)
            assertEquals(InterestRatePeriod.MONTHLY, action.ratePeriod)
            assertEquals(LoanType.FIXED_TERM, action.loanType)
            assertEquals("2027-01-01", action.maturityDate)
        }

        // First day of next month / 1st of next month / Hindi अगले महीने की पहली तारीख / next month alone all parse accurately,
        // while questions ("Did Munch take 2000 from me?") and repayments ("Munch returned 2000 he took from me") stay safe.
        val variants = listOf(
            "Rahul Verma borrowed 5000 rupees from me at 2% per month and will return it on the first day of next month" to ("Rahul Verma" to "2027-01-01"),
            "I gave 2000 rupees to Munch at 5% per month due अगले महीने की पहली तारीख" to ("Munch" to "2027-01-01"),
            "Munch took 2000 rupees from me at 5% per month and will return on end of next month" to ("Munch" to "2027-01-31"),
            "Amit Roy ne mujhse 3000 rupaye udhaar liye 2% monthly and will return next month" to ("Amit Roy" to "2027-01-21"),
        )
        for ((text, expected) in variants) {
            val res = decValidator.validate(parse("""{"intent":"GENERAL_QUESTION"}"""), userText = text)
            assertTrue("Expected Propose for '$text' but got $res", res is Understanding.Propose)
            val prop = (res as Understanding.Propose).action as CreateLoanAction
            assertEquals(expected.first, prop.borrowerName)
            assertEquals(LoanType.FIXED_TERM, prop.loanType)
            assertEquals(expected.second, prop.maturityDate)
        }

        val question = decValidator.validate(parse("""{"intent":"GET_LOAN_DETAILS","entities":{"borrower_name":"Rahul Sharma"}}"""), userText = "Did Rahul Sharma take a loan from me?")
        assertTrue(question is Understanding.Query)
        val repaid = decValidator.validate(parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":2000}}"""), userText = "Rahul Sharma returned 2000 he took from me today")
        assertTrue(repaid is Understanding.Clarify) // asks partial-payment interest basis, NOT CREATE_LOAN

        // Hindi colloquial "मेरे से ₹2000 लिए ... अगले महीने ही लौटा देगा" creates loan cleanly (not interest summary or repayment).
        val hindiPhrase = "मंथ्स ने मेरे से ₹2000 लिए 5% ब्याज पर और वह मुझे अगले महीने ही लौटा देगा"
        val hindiClarify = decValidator.validate(parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"date":"2027-01-21"}}"""), userText = hindiPhrase) as Understanding.Clarify
        assertTrue(hindiClarify.question.contains("5%"))
        val hindiProp = (decValidator.validate(hindiClarify.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals("मंथ्स", hindiProp.borrowerName)
        assertEquals(200_000L, hindiProp.principalPaise)
        assertEquals("5", hindiProp.rate)
        assertEquals(LoanType.FIXED_TERM, hindiProp.loanType)
        assertEquals("2027-01-21", hindiProp.maturityDate)
    }

    @Test fun `granted loan to borrower with rate for month compound interest and return date recovers cleanly`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21))
        val decValidator = IntentValidator(decLedger, CountingIds())
        val phrase = "I granted loan to Riya at rupees 5000 at 3% interest for month it's a compound interest and she will return it to me at 17th June 2027"

        // Even if a local model guesses ADD_BORROWER, GET_BORROWER_DETAILS, or puts the due date in `date`,
        // we never ask "add borrower or create loan?" and never confuse "for month" with compounding frequency.
        for (modelJson in listOf(
            """{"intent":"ADD_BORROWER","entities":{"borrower_name":"Riya"}}""",
            """{"intent":"GET_BORROWER_DETAILS","entities":{"borrower_name":"Riya"}}""",
            """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":3,"interest_period":"MONTHLY","interest_type":"COMPOUND","compounding":"MONTHLY","date":"2027-06-17"}}""",
            """{"intent":"UNKNOWN_INTENT","entities":{}}""",
        )) {
            val askCompounding = decValidator.validate(parse(modelJson), userText = phrase) as Understanding.Clarify
            assertTrue("Expected compounding frequency prompt for $modelJson, got: ${askCompounding.question}", askCompounding.question.contains("added to the balance", ignoreCase = true))
            val prop = (decValidator.validate(askCompounding.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
            assertEquals("Riya", prop.borrowerName)
            assertEquals(500_000L, prop.principalPaise)
            assertEquals("3", prop.rate)
            assertEquals(InterestRatePeriod.MONTHLY, prop.ratePeriod)
            assertEquals(InterestCalculationType.COMPOUND, prop.calculationType)
            assertEquals(CompoundingFrequency.MONTHLY, prop.compounding)
            assertEquals(LoanType.FIXED_TERM, prop.loanType)
            assertEquals("2027-06-17", prop.maturityDate)
        }

        // Typed reply ("quarterly") to the compounding prompt preserves 3% MONTHLY rate period from Turn 1.
        val turn1Prompt = (decValidator.validate(parse("""{"intent":"GET_BORROWER_DETAILS","entities":{"borrower_name":"Riya"}}"""), userText = phrase) as Understanding.Clarify).question
        val typedFollowUp = decValidator.validate(
            parse("""{"intent":"UNKNOWN_INTENT","entities":{}}"""),
            userText = "quarterly",
            priorUserText = turn1Prompt,
            priorConversation = listOf(turn1Prompt, phrase),
        ) as Understanding.Propose
        val typedLoan = typedFollowUp.action as CreateLoanAction
        assertEquals("Riya", typedLoan.borrowerName)
        assertEquals(InterestRatePeriod.MONTHLY, typedLoan.ratePeriod)
        assertEquals(CompoundingFrequency.QUARTERLY, typedLoan.compounding)
        assertEquals("2027-06-17", typedLoan.maturityDate)
    }

    @Test fun `hindi phonetic percent char parsent overrides hallucinated 18 percent and scrubs unstated prompt rate`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21))
        val decValidator = IntentValidator(decLedger, CountingIds())
        val hindiPhrase = "मैं रिया को ₹2000 उधार दिए चार परसेंट ब्याज के और वह मुझे 10 दिसंबर 2027 को लौटा देगी"

        // Even when small local model copies Riya/20000/18 from compactLocalPrompt, "चार परसेंट" yields 4% and ₹2,000.
        val hallucinated = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":20000,"interest_rate":18,"loan_type":"FIXED_TERM","maturity_date":"2027-11-01"}}"""
        val askPeriod = decValidator.validate(parse(hallucinated), userText = hindiPhrase) as Understanding.Clarify
        assertTrue("Expected 4% period question, got: ${askPeriod.question}", askPeriod.question.contains("4%"))
        assertFalse(askPeriod.question.contains("18%"))
        val prop = (decValidator.validate(askPeriod.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals("रिया", prop.borrowerName)
        assertEquals(200_000L, prop.principalPaise)
        assertEquals("4", prop.rate)
        assertEquals(LoanType.FIXED_TERM, prop.loanType)
        assertEquals("2027-12-10", prop.maturityDate)

        // When user gives no rate at all (even if day "18" appears in date), prompt example rate "18" is scrubbed.
        val noRatePhrase = "मैंने रिया को ₹2000 उधार दिए due 18 June 2027"
        val askRate = decValidator.validate(parse(hallucinated), userText = noRatePhrase) as Understanding.Clarify
        assertTrue("Expected rate prompt instead of hallucinated 18%, got: ${askRate.question}", askRate.question.contains("rate", ignoreCase = true))

        // Spoken "3% ब्याज पर हर महीने" overrides Qwen3-0.6B hallucinated DAILY period,
        // and unstated rate period ("चार परसेंट ब्याज के") scrubs hallucinated DAILY instead of rejecting (>1000%/yr).
        val byajParMonthly = "मैं रिया को ₹3000 उधार दिए 3% ब्याज पर हर महीने और वह मुझे लौटा देगी 10 जून 2027 को"
        val hallucinatedDaily = """{"intent":"GET_MONTHLY_SUMMARY","entities":{"borrower_name":"Riya","interest_rate":3,"interest_period":"DAILY","date":"2026-11-01"}}"""
        val monthlyProp = (decValidator.validate(parse(hallucinatedDaily), userText = byajParMonthly, forceHindi = false) as Understanding.Propose).action as CreateLoanAction
        assertEquals("3", monthlyProp.rate)
        assertEquals(InterestRatePeriod.MONTHLY, monthlyProp.ratePeriod)
        assertEquals("2027-06-10", monthlyProp.maturityDate)

        val unstatedPeriod = "मैं रिया को ₹2000 उधार दिए चार परसेंट ब्याज के और वह मुझे 10 दिसंबर 2027 को लौटा देगी"
        val hallucinatedUnstatedDaily = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":2000,"interest_rate":4,"interest_period":"DAILY","loan_type":"FIXED_TERM","maturity_date":"2027-12-10"}}"""
        val askPeriodAfterScrub = decValidator.validate(parse(hallucinatedUnstatedDaily), userText = unstatedPeriod, forceHindi = true) as Understanding.Clarify
        assertTrue("Expected rate-period clarification instead of DAILY rejection, got: ${askPeriodAfterScrub.question}", askPeriodAfterScrub.question.contains("4%"))
    }

    @Test fun `what if and what is ASR give me rupees 5000 routes to two-date simulate repayment`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21)).apply {
            borrower("b-rh", "Rahul")
            loan("l-rh", "b-rh", rupees = 30_000, rate = "4", lending = "2026-12-17")
        }
        val decValidator = IntentValidator(decLedger, CountingIds())
        val queries = listOf(
            "what if Rahul give me rupees 5000 on January 1st and what will be the interest on November 27" to """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":5000}}""",
            "what is Rahul give me rupees 5000 on January 1st and what will be the interest on November 27" to """{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul","date":"2027-01-01"}}""",
        )
        for ((phrase, modelJson) in queries) {
            val askBasis = decValidator.validate(parse(modelJson), userText = phrase) as Understanding.Clarify
            assertTrue("Expected remaining vs full basis prompt for '$phrase', got: ${askBasis.question}", askBasis.question.contains("1 Jan 2027"))
            assertTrue(askBasis.question.contains("₹30,000.00") && askBasis.question.contains("₹25,560.00"))
            assertEquals(2, askBasis.choices.size)
            assertTrue(askBasis.choices[0].label.contains("Remaining balance"))
            assertTrue(askBasis.choices[1].label.contains("Full original amount"))

            val simQuery = (decValidator.validate(askBasis.choices[0].interpretation, fromChoice = true) as Understanding.Query).query as LedgerQuery.SimulateRepayment
            assertEquals("l-rh", simQuery.loanId)
            assertEquals(500_000L, simQuery.amountPaise)
            assertEquals(java.time.LocalDate.of(2027, 1, 1), simQuery.repaymentDate)
            assertEquals(java.time.LocalDate.of(2027, 11, 27), simQuery.projectionDate)
            assertEquals(com.daraza.app.domain.model.InterestPrincipalBasis.REMAINING_PRINCIPAL, simQuery.principalBasis)

            val ans = LedgerQueryService(decLedger).answer(simQuery)
            assertTrue("Expected 27 Nov 2027 projection in summary: ${ans.summary}", ans.summary.contains("27 Nov 2027"))
            assertTrue(ans.summary.contains("saving", ignoreCase = true))
        }
    }

    @Test fun `broken village english lends repayments promises what-ifs and queries recover cleanly`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21)).apply {
            borrower("b-rh", "Rahul")
            borrower("b-lx", "Laxmi")
            loan("l-rh", "b-rh", rupees = 30_000, rate = "4", lending = "2026-12-17")
            loan("l-lx", "b-lx", rupees = 5_000, rate = "2", lending = "2026-11-21")
        }
        val decValidator = IntentValidator(decLedger, CountingIds())

        val lendRes = decValidator.validate(parse("""{"intent":"UNKNOWN_INTENT","entities":{}}"""), "give Riya 5000 3% month open")
        assertTrue("Expected Propose for 'give Riya 5000 3% month open', got: $lendRes", lendRes is Understanding.Propose)
        val lend = (lendRes as Understanding.Propose).action as CreateLoanAction
        assertEquals("Riya", lend.borrowerName)
        assertEquals(500_000L, lend.principalPaise)
        assertEquals("3", lend.rate)
        assertEquals(InterestRatePeriod.MONTHLY, lend.ratePeriod)
        assertEquals(LoanType.OPEN_ENDED, lend.loanType)

        val borrowRs = (decValidator.validate(parse("""{"intent":"CREATE_LOAN","entities":{"principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""), "Aman borrow 5000rs 2 per cent monthly open ended") as Understanding.Propose).action as CreateLoanAction
        assertEquals("Aman", borrowRs.borrowerName)
        assertEquals(500_000L, borrowRs.principalPaise)

        val whatIsDropped = decValidator.validate(parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul","date":"2027-01-01"}}"""), "what is Rahul give 5000 Jan 1 what intrst Nov 27") as Understanding.Clarify
        assertTrue(whatIsDropped.question.contains("1 Jan 2027") && whatIsDropped.question.contains("25,560"))

        val repay = (decValidator.validate(parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":2000}}"""), "Rahul give me 2000 today remaining") as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("l-rh", repay.loanId)
        assertEquals(200_000L, repay.amountPaise)
        assertEquals("2026-12-21", repay.date)

        val gotAskBasis = decValidator.validate(parse("""{"intent":"UNKNOWN_INTENT","entities":{}}"""), "got 1500 from Rahul yestarday") as Understanding.Clarify
        assertTrue(gotAskBasis.question.contains("20 Dec 2026"))
        val gotProp = (decValidator.validate(gotAskBasis.choices[0].interpretation, fromChoice = true) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("2026-12-20", gotProp.date)
        assertEquals(150_000L, gotProp.amountPaise)

        val promise = decValidator.validate(parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul","amount":2000}}"""), "Rahul will give me 2000 tmrw") as Understanding.Clarify
        assertTrue(promise.question.contains("promised for later", ignoreCase = true))

        val spose = decValidator.validate(parse("""{"intent":"CREATE_LOAN","entities":{}}"""), "spose Rahul pay 5000 Janury 1 what interest Novmber 27") as Understanding.Clarify
        assertTrue(spose.question.contains("1 Jan 2027") && spose.question.contains("25,560"))

        val topQ = (decValidator.validate(parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{}}"""), "who owe most") as Understanding.Query).query
        // Ensure KeywordIntent/GrammaticalRole + EntityResolver handle broken queries seamlessly
        assertTrue(topQ is LedgerQuery.Outstanding || topQ is LedgerQuery.TopBorrowers)
        val dateQ = (decValidator.validate(parse("""{"intent":"UNKNOWN_INTENT","entities":{}}"""), "when rahul take loan") as Understanding.Query).query as LedgerQuery.LoanDetails
        assertEquals("b-rh", dateQ.borrowerId)
        val intQ = (decValidator.validate(parse("""{"intent":"UNKNOWN_INTENT","entities":{}}"""), "rahul intrest how much Octuber 13") as Understanding.Query).query as LedgerQuery.Interest
        assertEquals("b-rh", intQ.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 10, 13), intQ.asOfDate)

        // Foreign currency must be rejected even if the model omits currency in JSON
        val usdReject = decValidator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"John","principal":500,"interest_rate":2,"interest_period":"MONTHLY"}}"""),
            "I lent John $500 at 2% monthly",
        )
        assertTrue("Expected USD Reject, got: $usdReject", usdReject is Understanding.Reject)

        // Future repayment date in completed verb form must reject cleanly instead of defaulting to today
        val futureRepayReject = decValidator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Laxmi","amount":500,"date":"2026-12-21"}}"""),
            "Laxmi paid 500 tomorrow",
        )
        assertTrue("Expected future repayment Reject, got: $futureRepayReject", futureRepayReject is Understanding.Reject)

        // Verbless Hinglish ko loans recover all terms cleanly even if model initially picked query/unknown
        val nehaLoan = (decValidator.validate(
            parse("""{"intent":"GET_PROJECTED_TOTAL","entities":{"date":"2027-06-21"}}"""),
            "Neha ko ek lakh 12% saalana 6 mahine baad",
        ) as Understanding.Propose).action as CreateLoanAction
        assertEquals("Neha", nehaLoan.borrowerName)
        assertEquals(10_000_000L, nehaLoan.principalPaise)
        assertEquals("12", nehaLoan.rate)
        assertEquals(InterestRatePeriod.YEARLY, nehaLoan.ratePeriod)
        assertEquals(LoanType.FIXED_TERM, nehaLoan.loanType)
        assertEquals("2027-06-21", nehaLoan.maturityDate)

        // Village Hinglish parso simulation
        val parsoSim = decValidator.validate(
            parse("""{"intent":"CLARIFICATION_REQUIRED","entities":{"borrower_name":"Laxmi"}}"""),
            "agar Laxmi giving 1500 parso what interest after 2 month",
        ) as Understanding.Clarify
        assertTrue("Expected 23 Dec 2026 in question, got: ${parsoSim.question}", parsoSim.question.contains("23 Dec 2026"))

        // Hallucinated foreign currency in JSON when user only spoke about rupees/principal edit must not mask history lock
        val histLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21)).apply {
            borrower("b-pr", "Priya")
            val rep = com.daraza.app.finance.Fx.repayment(id = "r1", date = "2026-12-01", interestPaise = 10_000L, principalPaise = 40_000L, loanId = "l-pr")
            loan("l-pr", "b-pr", rupees = 6_000, rate = "2", lending = "2026-11-01", repayments = listOf(rep))
        }
        val histLock = IntentValidator(histLedger, CountingIds()).validate(
            parse("""{"intent":"EDIT_LOAN","entities":{"borrower_name":"Priya","principal":8000,"currency":"USD"}}"""),
            "Priya principal change to 8000",
        ) as Understanding.Reject
        assertTrue("Expected history lock message instead of currency error, got: ${histLock.text}", histLock.text.contains("repayment", ignoreCase = true))

        // Hindi "कोई ब्याज नहीं लिया" + "अगले महीने ही लौटा देगी" must propose 0% fixed-term loan directly (even if small model leaks 18%).
        val noInterestHindi = (decValidator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":2000,"interest_rate":18,"interest_period":"DAILY"}}"""),
            "मैंने रिया को ₹2000 उधार दिए कोई ब्याज नहीं लिया और वह मुझे अगले महीने ही लौटा देगी",
        ) as Understanding.Propose).action as CreateLoanAction
        assertEquals("रिया", noInterestHindi.borrowerName)
        assertEquals(200_000L, noInterestHindi.principalPaise)
        assertEquals("0", noInterestHindi.rate)
        assertEquals(InterestRatePeriod.MONTHLY, noInterestHindi.ratePeriod)
        assertEquals(LoanType.FIXED_TERM, noInterestHindi.loanType)
        assertEquals("2027-01-21", noInterestHindi.maturityDate)

        // Hindi "<Name> ने मुझे <Amount> लिए ... और <Name2> ने <Amount2> लिए ..." splits cleanly into 2 choices without losing Name2 or transliterating Devanagari.
        val twoLoans = decValidator.validate(
            parse("""{"intent":"ADD_BORROWER","entities":{"borrower_name":"India"}}"""),
            "इंडिया ने मुझे ₹2000 लिए 3% ब्याज पर और रेखा ने ₹10000 लिए 8% ब्याज पर",
        ) as Understanding.Clarify
        assertEquals(2, twoLoans.choices.size)
        assertTrue(twoLoans.choices[0].label.contains("इंडिया") && twoLoans.choices[0].label.contains("2,000.00"))
        assertTrue(twoLoans.choices[1].label.contains("रेखा") && twoLoans.choices[1].label.contains("10,000.00"))
        val pickFirst = decValidator.validate(twoLoans.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Clarify
        assertTrue(pickFirst.question.contains("3%"))

        // Single Hindi "<Name> ने मुझे ₹2000 लिए 3% ब्याज पर" preserves Devanagari surface name "इंडिया" over LLM "India".
        val singleNeLiye = decValidator.validate(
            parse("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"India"}}"""),
            "इंडिया ने मुझे ₹2000 लिए 3% ब्याज पर",
        ) as Understanding.Clarify
        assertTrue(singleNeLiye.question.contains("3%"))
        val singleWithRate = decValidator.validate(singleNeLiye.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Clarify
        val singleOpen = (decValidator.validate(singleWithRate.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals("इंडिया", singleOpen.borrowerName)
        assertEquals(200_000L, singleOpen.principalPaise)
    }

    @Test fun `rural saikda rate, comma multi-loan, two-repayment split, and har 3 mahine open loan validate cleanly`() = runTest {
        val ledger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 21)).apply {
            borrower("b-rh", "राहुल")
            borrower("b-lx", "लक्ष्मी")
            loan("l-rh", "b-rh", rupees = 10_000, rate = "2", lending = "2026-12-01")
            loan("l-lx", "b-lx", rupees = 5_000, rate = "2", lending = "2026-12-01")
        }
        val validator = IntentValidator(ledger, CountingIds())

        // 1. Rural "दो रूपये सैकड़ा पर" extracts ₹5,000 principal (NOT ₹2) and 2% rate, and scrubs hallucinated COMPOUND & currency across Choice carryover.
        val saikdaAsk = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रमेश","principal":2,"interest_rate":2,"interest_type":"COMPOUND","currency":"USD"}}"""),
            "रमेश को 5000 दिए दो रूपये सैकड़ा पर open",
        ) as Understanding.Clarify
        assertTrue(saikdaAsk.question.contains("2%"))
        val saikdaLoan = (validator.validate(saikdaAsk.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Propose).action as CreateLoanAction
        assertEquals("रमेश", saikdaLoan.borrowerName)
        assertEquals(500_000L, saikdaLoan.principalPaise)
        assertEquals("2", saikdaLoan.rate)
        assertEquals(InterestRatePeriod.MONTHLY, saikdaLoan.ratePeriod)
        assertEquals(LoanType.OPEN_ENDED, saikdaLoan.loanType)

        // 2. Comma-separated Hindi multi-loan without "और" splits into two selectable borrower choices.
        val commaMulti = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"अमित","principal":2000}}"""),
            "अमित ने ₹2000 लिए 3% पर, रेखा ने ₹5000 लिए 4% पर",
        ) as Understanding.Clarify
        assertEquals(2, commaMulti.choices.size)
        assertTrue(commaMulti.choices[0].label.contains("अमित") && commaMulti.choices[0].label.contains("2,000.00"))
        assertTrue(commaMulti.choices[1].label.contains("रेखा") && commaMulti.choices[1].label.contains("5,000.00"))

        // 3. Two repayments in one message clarify which borrower repayment to record first, then produce RecordRepaymentAction.
        val twoRepays = validator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल","amount":1000}}"""),
            "राहुल ने 1000 वापस किए और लक्ष्मी ने 500 दिए",
        ) as Understanding.Clarify
        assertEquals(2, twoRepays.choices.size)
        assertTrue(twoRepays.choices[0].label.contains("राहुल") && twoRepays.choices[0].label.contains("1,000.00"))
        assertTrue(twoRepays.choices[1].label.contains("लक्ष्मी") && twoRepays.choices[1].label.contains("500.00"))
        val pickFirst = validator.validate(twoRepays.choices[0].interpretation, fromChoice = true, forceHindi = true)
        val repayAction = when (pickFirst) {
            is Understanding.Propose -> pickFirst.action as RecordRepaymentAction
            is Understanding.Clarify -> (validator.validate(pickFirst.choices[0].interpretation, fromChoice = true, forceHindi = true) as Understanding.Propose).action as RecordRepaymentAction
            else -> error("Expected repayment Propose/Clarify, got $pickFirst")
        }
        assertEquals("राहुल", repayAction.borrowerName)
        assertEquals(100_000L, repayAction.amountPaise)

        // 4. "12% हर 3 महीने ब्याज पर open" resolves QUARTERLY open-ended loan without inventing a 3-month FIXED_TERM maturity date.
        val qtrRes = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"राम","principal":5000,"interest_rate":12,"loan_type":"FIXED_TERM","maturity_date":"2027-03-21"}}"""),
            "राम को 5000 दिए 12% हर 3 महीने ब्याज पर open",
        ) as Understanding.Propose
        val qtrLoan = qtrRes.action as CreateLoanAction
        assertEquals("राम", qtrLoan.borrowerName)
        assertEquals(500_000L, qtrLoan.principalPaise)
        assertEquals("12", qtrLoan.rate)
        assertEquals(InterestRatePeriod.QUARTERLY, qtrLoan.ratePeriod)
        assertEquals(LoanType.OPEN_ENDED, qtrLoan.loanType)
        assertEquals(null, qtrLoan.maturityDate)
    }

    @Test fun `negated non-payment hypothetical projects balance or interest instead of asking repayment amount`() = runTest {
        val ledger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 22)).apply {
            borrower("b-rk", "Rekha")
            loan(
                id = "l-rk",
                borrowerId = "b-rk",
                rupees = 30_000,
                rate = "2",
                lending = "2026-12-22",
                type = LoanType.FIXED_TERM,
                maturity = "2027-03-22",
            )
        }
        val validator = IntentValidator(ledger, CountingIds())

        // Even when a small local LLM classifies "if Rekha doesn't pays me till August 2027 how much she has to pay me"
        // as SIMULATE_REPAYMENT, it must project Rekha's balance as of 31 Aug 2027 assuming no repayments.
        val balRes = validator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rekha"}}"""),
            "if Rekha doesn't pays me till August 2027 how much she has to pay me",
        ) as Understanding.Query
        val balQuery = balRes.query as LedgerQuery.Outstanding
        assertEquals("b-rk", balQuery.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 8, 31), balQuery.asOfDate)

        val ans = LedgerQueryService(ledger).answer(balQuery)
        assertTrue("Expected 31 Aug 2027 in summary: ${ans.summary}", ans.summary.contains("31 Aug 2027"))
        assertTrue("Expected assuming no repayments in summary: ${ans.summary}", ans.summary.contains("assuming no repayments", ignoreCase = true))
        assertTrue("Expected fixed-term due-date total ₹31,800.00 in summary: ${ans.summary}", ans.summary.contains("31,800.00"))

        // Interest variant routes to projected GET_INTEREST_SUMMARY as of 31 Aug 2027.
        val intRes = validator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rekha"}}"""),
            "if Rekha doesn't pay me till August 2027 how much interest will I earn",
        ) as Understanding.Query
        val intQuery = intRes.query as LedgerQuery.Interest
        assertEquals("b-rk", intQuery.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 8, 31), intQuery.asOfDate)

        // Hindi Devanagari equivalent routes to projected balance as well (even when prior turn was a what-if prompt).
        val hiRes = validator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{}}"""),
            userText = "अगर Rekha अगस्त 2027 तक पैसे नहीं देती तो उसे कितना देना होगा",
            priorUserText = "How much would Rekha pay back? Type any amount",
            priorConversation = listOf("How much would Rekha pay back? Type any amount"),
        ) as Understanding.Query
        val hiQuery = hiRes.query as LedgerQuery.Outstanding
        assertEquals("b-rk", hiQuery.borrowerId)
        assertEquals(java.time.LocalDate.of(2027, 8, 31), hiQuery.asOfDate)
    }

    @Test fun `what if with projection horizon asks repayment date and explains accrued interest and allocation rule`() = runTest {
        val decLedger = FakeLedger(today = java.time.LocalDate.of(2026, 12, 22)).apply {
            borrower("b-lx", "Laxmi")
            loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        }
        val decValidator = IntentValidator(decLedger, CountingIds())
        val phrase = "What if Laxmi returns me 2000 rupees, how much interest I'll gain from her till June 17th 2027"

        // Single future date in projection clause ("... how much interest I'll gain ... till June 17th 2027")
        // must NOT silently assume repayment happens 6 months later on 17 Jun 2027.
        val askWhen = decValidator.validate(
            parse("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Laxmi","amount":2000}}"""),
            phrase,
        ) as Understanding.Clarify
        assertTrue("Expected question asking when payment occurs with 17 Jun 2027 horizon: ${askWhen.question}",
            askWhen.question.contains("when would the payment be made") && askWhen.question.contains("17 Jun 2027"))
        assertTrue(askWhen.choices.any { it.label == "Today (22 Dec 2026)" })
        assertTrue(askWhen.choices.any { it.label == "On 17 Jun 2027" })

        // Choosing "Today (22 Dec 2026)" keeps projectionDate = 2027-06-17 and shows exact accrued interest + allocation rule.
        val todayChoice = askWhen.choices.first { it.label == "Today (22 Dec 2026)" }
        val askTodayBasis = decValidator.validate(todayChoice.interpretation, fromChoice = true) as Understanding.Clarify
        assertTrue("Expected ₹5,210.00 total due (₹5,000.00 + ₹210.00) and interest-first rule: ${askTodayBasis.question}",
            askTodayBasis.question.contains("₹5,210.00") &&
                askTodayBasis.question.contains("₹5,000.00 principal + ₹210.00 accrued interest") &&
                askTodayBasis.question.contains("interest-first rule") &&
                askTodayBasis.question.contains("₹210.00") &&
                askTodayBasis.question.contains("₹1,790.00") &&
                askTodayBasis.question.contains("₹3,210.00"))
        val simToday = (decValidator.validate(askTodayBasis.choices[0].interpretation, fromChoice = true) as Understanding.Query).query as LedgerQuery.SimulateRepayment
        assertEquals(java.time.LocalDate.of(2026, 12, 22), simToday.repaymentDate)
        assertEquals(java.time.LocalDate.of(2027, 6, 17), simToday.projectionDate)
        val todayAns = LedgerQueryService(decLedger).answer(simToday)
        assertTrue(todayAns.lines.any { it.label == "Principal before" && it.value == "₹5,000.00" })
        assertTrue(todayAns.lines.any { it.label == "Accrued interest before" && it.value == "₹210.00" })
        assertTrue(todayAns.lines.any { it.label == "Allocation rule" && it.value == "interest-first" })

        // Choosing "On 17 Jun 2027" explicitly justifies why ₹4,960.00 remains (₹1,960.00 accrued interest by 17 Jun 2027 -> ₹40.00 principal).
        val junChoice = askWhen.choices.first { it.label == "On 17 Jun 2027" }
        val askJunBasis = decValidator.validate(junChoice.interpretation, fromChoice = true) as Understanding.Clarify
        assertTrue("Expected full breakdown for ₹4,960.00: ${askJunBasis.question}",
            askJunBasis.question.contains("₹6,960.00") &&
                askJunBasis.question.contains("₹1,960.00 accrued interest") &&
                askJunBasis.question.contains("interest-first rule") &&
                askJunBasis.question.contains("₹40.00") &&
                askJunBasis.question.contains("₹4,960.00"))

        // Typing "today" after the prompt inherits projectionDate = 2027-06-17 from the assistant turn.
        val typedTodayBasis = decValidator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            "today",
            priorUserText = askWhen.question,
            priorConversation = listOf(askWhen.question, phrase),
        ) as Understanding.Clarify
        assertEquals("2027-06-17", typedTodayBasis.choices[0].interpretation.entities.projectionDate)

        // Hindi basis-clarification prompt also explains accrued interest and allocation rule explicitly.
        val askHiBasis = decValidator.validate(
            junChoice.interpretation,
            fromChoice = true,
            forceHindi = true,
        ) as Understanding.Clarify
        assertTrue("Expected Hindi breakdown: ${askHiBasis.question}",
            askHiBasis.question.contains("अर्जित ब्याज ₹1,960.00") &&
                askHiBasis.question.contains("पहले ब्याज, फिर मूलधन नियम") &&
                askHiBasis.question.contains("₹40.00") &&
                askHiBasis.question.contains("₹4,960.00"))
    }

    @Test fun `bare number reply to interest rate question preserves principal and sets rate`() = runTest {
        val turn1 = "I gave 5000 to Rakesh"
        val ratePrompt = "What interest rate should I use for Rakesh's loan? You can say 0 for no interest."

        // Even when a small local model misparses bare "6" as principal=6 and rate=0% MONTHLY,
        // it must keep ₹5,000.00 principal from Turn 1, set rate=6, and ask the rate period.
        val askPeriod = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rakesh","principal":6,"interest_rate":0,"interest_period":"MONTHLY"}}"""),
            userText = "6",
            priorUserText = ratePrompt,
            priorConversation = listOf(ratePrompt, turn1),
        ) as Understanding.Clarify
        assertTrue("Expected rate-period question for 6%, got: ${askPeriod.question}",
            askPeriod.question.contains("6%") && askPeriod.question.contains("per month"))
        assertEquals(500_000L, askPeriod.choices[0].interpretation.entities.principalPaise)
        assertEquals("6", askPeriod.choices[0].interpretation.entities.rate)

        // With explicit period ("6 monthly"), preserves ₹5,000.00 and shows 6% per month in open-vs-fixed prompt.
        val askType = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rakesh","principal":6,"interest_rate":0}}"""),
            userText = "6 monthly",
            priorUserText = ratePrompt,
            priorConversation = listOf(ratePrompt, turn1),
        ) as Understanding.Clarify
        assertTrue("Expected Rakesh ₹5,000.00 (6% per month), got: ${askType.question}",
            askType.question.contains("₹5,000.00") && askType.question.contains("6% per month"))

        // Bare "0" keeps ₹5,000.00 and sets 0% rate cleanly.
        val zeroType = validator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            userText = "0",
            priorUserText = ratePrompt,
            priorConversation = listOf(ratePrompt, turn1),
        ) as Understanding.Clarify
        assertTrue("Expected Rakesh ₹5,000.00 (0%), got: ${zeroType.question}",
            zeroType.question.contains("₹5,000.00") && zeroType.question.contains("0%"))

        // Hindi word reply ("छह") to Hindi rate prompt also preserves principal.
        val hiRatePrompt = "रिया के कर्ज़ पर क्या ब्याज दर रखनी है? बिना ब्याज के लिए 0 कह सकते हैं।"
        val hiAskPeriod = validator.validate(
            parse("""{"intent":"UNKNOWN_INTENT"}"""),
            userText = "छह",
            priorUserText = hiRatePrompt,
            priorConversation = listOf(hiRatePrompt, "मैंने रिया को 5000 उधार दिए"),
            forceHindi = true,
        ) as Understanding.Clarify
        assertTrue("Expected Hindi 6% period question, got: ${hiAskPeriod.question}",
            hiAskPeriod.question.contains("6%") && hiAskPeriod.choices[0].interpretation.entities.principalPaise == 500_000L)
    }
}
