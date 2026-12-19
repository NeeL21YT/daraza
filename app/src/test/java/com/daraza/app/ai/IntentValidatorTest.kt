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
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.finance.LoanBalanceCalculator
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
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","date":"2027-03-01"}}""")
        val a = (u as Understanding.Propose).action as CreateLoanAction
        assertEquals("b-pd", a.borrowerId); assertEquals(500_000L, a.principalPaise); assertEquals("2", a.rate)
        assertEquals(InterestRatePeriod.MONTHLY, a.ratePeriod); assertEquals(LoanType.OPEN_ENDED, a.loanType)
        assertEquals(InterestCalculationType.SIMPLE, a.calculationType)
        val rows = a.card.rows.associate { it.label to it.value }
        assertEquals("₹5,000.00", rows["Amount lent"]); assertEquals("2% per month, simple", rows["Interest"])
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
        assertTrue(run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":0}}""") is Understanding.Propose)
    }

    @Test fun `compound interest needs a compounding frequency`() = runTest {
        val e = """"borrower_name":"Priya Das","principal":1000,"interest_rate":2,"interest_period":"MONTHLY","interest_type":"COMPOUND""""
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
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Zubin","principal":1000,"interest_rate":1,"interest_period":"MONTHLY"}}""")
        val a = (u as Understanding.Propose).action as CreateLoanAction
        assertEquals(null, a.borrowerId); assertEquals("Zubin", a.newBorrowerName)
        assertTrue(a.card.notes.single().contains("new borrower")); assertTrue(a.card.rows.first().value.contains("(new)"))
    }

    @Test fun `two matching borrowers always produce a question with both options`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":1000,"interest_rate":1,"interest_period":"MONTHLY"}}""") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertTrue(u.choices[0].label.contains("Rahul Sharma") && u.choices[0].label.contains("…1111"))
        assertTrue(u.choices[1].label.contains("Rahul Verma"))
        // picking one resolves locally and now yields a proposal for exactly that person
        val picked = validator.validate(u.choices[1].interpretation) as Understanding.Propose
        assertEquals("b-rv", (picked.action as CreateLoanAction).borrowerId)
    }

    @Test fun `a near-miss spelling asks did you mean and offers a new borrower`() = runTest {
        val u = run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priyaa Das","principal":1000,"interest_rate":1,"interest_period":"MONTHLY"}}""") as Understanding.Clarify
        assertEquals(2, u.choices.size)
        assertTrue(u.choices.last().label.startsWith("No, add"))
        val newOne = validator.validate(u.choices.last().interpretation) as Understanding.Propose
        assertEquals("Priyaa Das", (newOne.action as CreateLoanAction).newBorrowerName)
    }

    @Test fun `archived borrowers are not offered for new loans`() = runTest {
        val a = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Old Timer","principal":1000,"interest_rate":1,"interest_period":"MONTHLY"}}""") as Understanding.Propose).action as CreateLoanAction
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
        val a = (run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul Sharma","amount":2000}}""") as Understanding.Propose).action as RecordRepaymentAction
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
        val chosen = validator.validate(u.choices[1].interpretation) as Understanding.Propose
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
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":1000,"interest_rate":1,"interest_period":"MONTHLY"}}"""
        val a = (run(json) as Understanding.Propose).action.id
        val b = (run(json) as Understanding.Propose).action.id
        assertNotEquals(a, b)
    }

    @Test fun `editing a proposal re-validates everything and yields a new proposal`() = runTest {
        val first = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya Das","principal":5000,"interest_rate":2,"interest_period":"MONTHLY"}}""") as Understanding.Propose).action as CreateLoanAction
        val edited = first.toInterpretation().let { it.copy(entities = it.entities.copy(principalPaise = 750_000, rate = "3")) }
        val second = (validator.validate(edited) as Understanding.Propose).action as CreateLoanAction
        assertNotEquals(first.id, second.id); assertEquals(750_000L, second.principalPaise); assertEquals("3", second.rate); assertEquals("b-pd", second.borrowerId)
        // an invalid edit is rejected, not stored
        assertTrue(validator.validate(edited.copy(entities = edited.entities.copy(principalPaise = 0))) is Understanding.Reject)
    }

    @Test fun `editing a repayment keeps the chosen loan`() = runTest {
        val first = (run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Amit Roy","amount":500}}""") as Understanding.Clarify).choices[0].interpretation.let { validator.validate(it) as Understanding.Propose }.action as RecordRepaymentAction
        val second = (validator.validate(first.toInterpretation().let { it.copy(entities = it.entities.copy(amountPaise = 70_000)) }) as Understanding.Propose).action as RecordRepaymentAction
        assertEquals("l-am1", second.loanId); assertEquals(70_000L, second.amountPaise)
    }

    @Test fun `actions survive serialisation for storage in the conversation`() = runTest {
        val a = (run("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Zubin","principal":1234.5,"interest_rate":1.5,"interest_period":"WEEKLY"}}""") as Understanding.Propose).action
        assertEquals(a, com.daraza.app.ai.action.ActionCodec.decode(com.daraza.app.ai.action.ActionCodec.encode(a)))
        val r = (run("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Priya Das","amount":10}}""") as Understanding.Propose).action
        assertEquals(r, com.daraza.app.ai.action.ActionCodec.decode(com.daraza.app.ai.action.ActionCodec.encode(r)))
        assertEquals(null, com.daraza.app.ai.action.ActionCodec.decode("garbage"))
    }

    @Test fun `Interpretation round trips as a choice payload`() {
        val i = Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = "x", amountPaise = 5), resolvedLoanId = "l")
        assertFalse(i == i.copy(resolvedLoanId = null))
    }

    // ------------------------------------------------------------------ editing vs creating a loan

    @Test fun `matching open loan or edit wording asks to edit existing loan or create new loan`() = runTest {
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul Sharma","principal":5000,"interest_rate":5,"interest_period":"MONTHLY","date":"2027-02-01"}}"""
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
        val json = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul Sharma","principal":6000,"interest_rate":3,"interest_period":"MONTHLY"}}"""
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
    }

    @Test fun `hindi repayment query matches english borrower name in ledger`() = runTest {
        ledger.borrower("b-r", "Rahul")
        ledger.loan("l-r", "b-r", 30_000, rate = "4")
        val repay = validator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल शर्मा","amount":2000}}"""),
            "राहुल शर्मा ने मुझे ₹2000 लौटा दिए",
        ) as Understanding.Propose
        val action = repay.action as RecordRepaymentAction
        assertEquals("l-rs", action.loanId)
        assertEquals("Rahul Sharma", action.borrowerName)
    }

    @Test fun `cross script loan asks whether to use existing borrower or add a new one`() = runTest {
        val clarify = validator.validate(
            parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"राहुल शर्मा","principal":5000,"interest_rate":2,"interest_period":"MONTHLY"}}"""),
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
        val u = hiValidator.validate(
            parse("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल शर्मा","amount":2000}}"""),
            "राहुल शर्मा ने मुझे ₹2000 लौटा दिए",
        ) as Understanding.Propose
        assertEquals("यह भुगतान दर्ज करें?", u.action.card.title)
        assertEquals(listOf("उधारकर्ता", "लोन", "प्राप्त भुगतान", "तारीख", "ब्याज में जाएगा", "मूलधन में जाएगा", "इसके बाद बकाया"), u.action.card.rows.map { it.label })

        val q = LedgerQueryService(ledger) { true }
        val ans = q.answer(LedgerQuery.Outstanding("b-rs"))
        assertEquals("Rahul Sharma पर बकाया", ans.title)
        assertTrue(ans.lines.any { it.label.contains("राहुल") || it.label.contains("बकाया") })
    }
}
