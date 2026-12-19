package com.daraza.app.ai

import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatResponse
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ConversationProvider
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.query.AmountGuard
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.domain.model.Money
import com.daraza.app.finance.Fx
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Scripted stand-in for Gemini: replies come from a queue, and every request is recorded. */
class ScriptedProvider(vararg replies: AiResult<ChatResponse>) : ConversationProvider {
    val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<Pair<List<AiChatMessage>, ChatOptions>>()
    override suspend fun testConnection() = ConnectionResult.Connected
    override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions): AiResult<ChatResponse> {
        requests += messages to options
        return queue.removeFirstOrNull() ?: AiResult.Failure(AiError.Network)
    }
}

fun text(s: String): AiResult<ChatResponse> = AiResult.Success(ChatResponse(s))

class AssistantEngineTest {
    private val ledger = FakeLedger()
    private val settings: AiProviderSettings = InMemoryAiProviderSettings()

    @Before fun seed() {
        ledger.borrower("b-rs", "Rahul Sharma"); ledger.borrower("b-pd", "Priya Das"); ledger.borrower("b-am", "Amit Roy")
        // Rahul: ₹5,000 at 2%/month from 2027-02-01, ₹1,000 repaid on 2027-02-20 (interest first: ₹70 interest by that date? computed by engine)
        ledger.loan("l-rs", "b-rs", 5_000, repayments = listOf(Fx.repayment("r1", "2027-02-20", 0, Fx.rs(1_000))))
        ledger.loan("l-pd", "b-pd", 10_000, lending = "2027-01-01", type = com.daraza.app.domain.model.LoanType.FIXED_TERM, maturity = "2027-02-01")
        ledger.loan("l-am", "b-am", 2_000, lending = "2027-02-10")
    }

    private fun engine(provider: ConversationProvider) =
        AssistantEngine(provider, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings) { ledger.today }

    private fun user(t: String) = listOf(AiChatMessage(ChatRole.USER, t))

    // ------------------------------------------------------------------ interpretation flow

    @Test fun `a question is interpreted, computed locally and reworded using only local figures`() = runTest {
        val outstanding = ledger.balanceOn("l-rs", ledger.today)
        val owed = (outstanding as com.daraza.app.domain.error.DomainResult.Success).value.totalOutstanding
        val provider = ScriptedProvider(
            text("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}"""),
            text("Rahul currently owes you ${com.daraza.app.util.CurrencyFormatter.formatInr(owed.paise)}, including interest."),
        )
        val r = engine(provider).handle(user("How much does Rahul owe me?")) as EngineResult.Answer
        assertTrue(r.reworded); assertTrue(r.text.contains(com.daraza.app.util.CurrencyFormatter.formatInr(owed.paise)))
        assertTrue(r.lines.any { it.value == com.daraza.app.util.CurrencyFormatter.formatInr(owed.paise) })
        // call 1 carried only the conversation; call 2 carried only the minimal facts for THIS question
        assertEquals("How much does Rahul owe me?", provider.requests[0].first.single().text)
        val facts = provider.requests[1].first.single().text
        assertTrue(facts.contains("Rahul Sharma")); assertFalse(facts.contains("Priya")); assertFalse(facts.contains("Amit"))
    }

    @Test fun `wording that invents an amount is discarded in favour of the local sentence`() = runTest {
        val provider = ScriptedProvider(
            text("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}"""),
            text("Rahul owes you ₹99,999 right now."),
        )
        val r = engine(provider).handle(user("How much does Rahul owe me?")) as EngineResult.Answer
        assertFalse(r.reworded); assertFalse(r.text.contains("99,999")); assertTrue(r.text.contains("Rahul Sharma currently owes you"))
    }

    @Test fun `if the reword call fails the user still gets the local answer`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"GET_TOTAL_LENT"}"""), AiResult.Failure(AiError.Timeout))
        val r = engine(provider).handle(user("How much have I lent?")) as EngineResult.Answer
        assertFalse(r.reworded); assertTrue(r.text.contains("₹17,000.00"))
    }

    @Test fun `a financial request produces a proposal and no write happens inside the engine`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY"}}"""))
        val r = engine(provider).handle(user("Give Priya ₹5,000 at 2% monthly interest.")) as EngineResult.Proposal
        assertEquals("Create this loan?", r.action.card.title)
        assertEquals(1, provider.requests.size) // no reword call for proposals
        assertEquals(3, ledger.snapshots.size) // the (fake) ledger is untouched: the engine has no write path
    }

    @Test fun `invalid JSON gets exactly one repair attempt`() = runTest {
        val provider = ScriptedProvider(text("Sure, here you go!"), text("""{"intent":"GET_OVERDUE_LOANS"}"""), text("Priya's loan is overdue."))
        val r = engine(provider).handle(user("overdue?"))
        assertTrue(r is EngineResult.Answer)
        assertEquals(3, provider.requests.size)
        assertTrue(provider.requests[1].first.last().text.contains("not valid JSON"))
    }

    @Test fun `two malformed answers in a row fail without looping`() = runTest {
        val provider = ScriptedProvider(text("nope"), text("still nope"))
        assertEquals(EngineResult.Failed(AiError.InvalidResponse), engine(provider).handle(user("hi")))
        assertEquals(2, provider.requests.size)
    }

    @Test fun `provider failures are reported untouched so the screen can offer retry`() = runTest {
        for (e in listOf(AiError.NotConfigured, AiError.InvalidApiKey, AiError.RateLimited(5), AiError.Network, AiError.QuotaExceeded)) {
            assertEquals(EngineResult.Failed(e), engine(ScriptedProvider(AiResult.Failure(e))).handle(user("hello")))
        }
    }

    @Test fun `missing details come back as a question`() = runTest {
        val r = engine(ScriptedProvider(text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya"}}"""))).handle(user("Give Priya some money"))
        assertTrue((r as EngineResult.Clarification).question.contains("How much money"))
    }

    @Test fun `only the last few turns are sent and the system prompt carries today's date and the schema`() = runTest {
        val history = (1..20).map { AiChatMessage(if (it % 2 == 1) ChatRole.USER else ChatRole.MODEL, "turn $it") }
        val provider = ScriptedProvider(text("""{"intent":"GENERAL_QUESTION","reply":"ok"}"""))
        engine(provider).handle(history)
        assertEquals(8, provider.requests[0].first.size)
        assertEquals("turn 20", provider.requests[0].first.last().text)
        val opts = provider.requests[0].second
        assertTrue(opts.systemInstruction!!.contains("2027-03-01")); assertTrue(opts.jsonSchema != null && opts.json)
    }

    @Test fun `the system prompt forbids inventing and tells the model it does not calculate`() {
        val p = com.daraza.app.ai.intent.IntentSchema.systemPrompt(java.time.LocalDate.parse("2027-03-01"), "Hindi")
        assertTrue(p.contains("NEVER invent")); assertTrue(p.contains("never calculate")); assertTrue(p.contains("Hindi"))
    }

    @Test fun `the system prompt teaches Hinglish money talk and the loan versus repayment difference`() {
        val p = com.daraza.app.ai.intent.IntentSchema.systemPrompt(java.time.LocalDate.parse("2027-03-01"), "English")
        for (needle in listOf("paanch hazaar", "hazaar", "lakh", "udhaar", "byaj", "baaki", "wapas", "jama", "X ko ... diye", "X ne ... diye", "Devanagari", "aaj = today", "do not translate"))
            assertTrue(needle, p.contains(needle, ignoreCase = true))
        // every example phrase from the voice spec is covered by an example in the prompt
        for (phrase in listOf("Rahul ko paanch hazaar rupaye diye", "Aaj Suresh ne teen hazaar diye", "Maine Priya ko 10000 rupaye udhaar diye", "Mohan ne two thousand rupees wapas kiye", "Rahul ko kitna paisa dena baaki hai", "Show my overdue loans"))
            assertTrue(phrase, p.contains(phrase))
    }

    @Test fun `hinglish transcripts reach Gemini untouched`() = runTest {
        val spoken = "Rahul ko पाँच हज़ार rupaye udhaar diye, 2 percent monthly"
        val provider = ScriptedProvider(text("""{"intent":"UNKNOWN_INTENT"}"""))
        engine(provider).handle(listOf(AiChatMessage(ChatRole.USER, spoken)))
        assertEquals(spoken, provider.requests[0].first.single().text) // no translation, no transliteration, no trimming of scripts
    }

    // ------------------------------------------------------------------ the amount guard

    @Test fun `amount guard accepts only known amounts`() {
        val allowed = setOf(510_000L, 62_000_000L)
        assertTrue(AmountGuard.isFaithful("Rahul owes ₹5,100 now.", allowed))
        assertTrue(AmountGuard.isFaithful("Rahul owes ₹5,100.00 now.", allowed))
        assertTrue(AmountGuard.isFaithful("Rs. 5,100 and ₹6,20,000", allowed))
        assertFalse(AmountGuard.isFaithful("Rahul owes ₹5,200.", allowed))
        assertFalse(AmountGuard.isFaithful("about 5100 rupees plus 300 rupees", allowed))
        assertFalse(AmountGuard.isFaithful("₹5.1 thousand", allowed))
        assertFalse(AmountGuard.isFaithful("1.5 lakh", setOf(15_000_000L)))
        assertTrue(AmountGuard.isFaithful("Nobody owes you anything.", emptySet()))
    }

    // ------------------------------------------------------------------ query numbers equal the engine's

    @Test fun `every query figure matches the engine exactly`() = runTest {
        val q = LedgerQueryService(ledger)
        val view = ledger.portfolio()
        val total = q.answer(LedgerQuery.TotalLent)
        assertTrue(total.lines.any { it.label == "Total lent" && it.value == com.daraza.app.util.CurrencyFormatter.formatInr(view.summary.totalLent.paise) })
        assertTrue(total.lines.any { it.label == "Still owed to you" && it.value == com.daraza.app.util.CurrencyFormatter.formatInr(view.summary.totalOutstanding.paise) })

        val rahul = q.answer(LedgerQuery.Outstanding("b-rs"))
        val engine = (ledger.balanceOn("l-rs", ledger.today) as com.daraza.app.domain.error.DomainResult.Success).value
        assertTrue(rahul.lines.first().value == com.daraza.app.util.CurrencyFormatter.formatInr(engine.totalOutstanding.paise))
        assertTrue(rahul.allowedPaise.contains(engine.totalOutstanding.paise))
    }

    @Test fun `top borrower overdue and counts`() = runTest {
        val q = LedgerQueryService(ledger)
        assertTrue(q.answer(LedgerQuery.TopBorrowers).summary.startsWith("Priya Das owes you the most"))
        val overdue = q.answer(LedgerQuery.Overdue)
        assertTrue(overdue.summary.contains("1 loan is overdue")); assertTrue(overdue.lines.first().label.contains("Priya Das"))
        assertTrue(q.answer(LedgerQuery.ActiveBorrowerCount).summary.contains("3 borrowers with open loans"))
        assertTrue(q.answer(LedgerQuery.BorrowerDetails("b-am")).lines.any { it.label == "Owed now" })
    }

    @Test fun `repayment history lists the real repayments`() = runTest {
        val a = LedgerQueryService(ledger).answer(LedgerQuery.RepaymentHistory("b-rs"))
        assertEquals("₹1,000.00", a.lines.single().value); assertTrue(a.summary.contains("latest was ₹1,000.00"))
        assertTrue(LedgerQueryService(ledger).answer(LedgerQuery.RepaymentHistory("b-pd")).summary.contains("hasn't made any repayments"))
    }

    @Test fun `interest summaries separate accrued from received`() = runTest {
        val a = LedgerQueryService(ledger).answer(LedgerQuery.Interest(TimePeriod.THIS_MONTH))
        val labels = a.lines.map { it.label }
        assertTrue("Interest accrued in this period" in labels && "Interest actually received" in labels && "Interest still owed to you" in labels)
        val monthly = LedgerQueryService(ledger).answer(LedgerQuery.Monthly(java.time.YearMonth.parse("2027-02")))
        assertTrue(monthly.title.contains("February 2027")); assertTrue(monthly.lines.first { it.label == "New loans" }.value == "2")
    }

    @Test fun `explaining a loan lists the terms and the engine's balance`() = runTest {
        val a = LedgerQueryService(ledger).answer(LedgerQuery.ExplainInterest("l-rs"))
        val labels = a.lines.associate { it.label to it.value }
        assertEquals("2% per month", labels["Interest rate"]); assertTrue(labels["Interest type"]!!.startsWith("Simple"))
        assertTrue(labels["Day counting"]!!.contains("30/360")); assertTrue(a.facts.contains("Total owed now"))
        assertNull(a.lines.firstOrNull { it.label == "Interest added to the balance" })
    }

    @Test fun `an unknown loan or borrower is reported as not found`() = runTest {
        assertEquals("I couldn't find that record.", LedgerQueryService(ledger).answer(LedgerQuery.ExplainInterest("nope")).summary)
        assertEquals("I couldn't find that record.", LedgerQueryService(ledger).answer(LedgerQuery.BorrowerDetails("nope")).summary)
        val empty = FakeLedger()
        assertTrue(LedgerQueryService(empty).answer(LedgerQuery.TotalLent).summary.contains("haven't recorded any loans"))
        assertEquals(Money.ZERO, Money.ZERO)
    }

    @Test fun `follow up rate edit classified as CREATE_LOAN asks whether to edit or create`() = runTest {
        val provider = ScriptedProvider(
            text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":5000,"interest_rate":5,"interest_period":"MONTHLY","date":"2027-02-01"}}"""),
        )
        val eng = engine(provider)
        val clarify = eng.handle(user("इंटरेस्ट को 5% कर दो")) as EngineResult.Clarification
        assertEquals(listOf("Edit existing loan", "Create a new loan"), clarify.choices.map { it.label })
        val proposal = eng.resolve(clarify.choices[0].interpretation, "इंटरेस्ट को 5% कर दो") as EngineResult.Proposal
        val edit = proposal.action as com.daraza.app.ai.action.EditLoanAction
        assertEquals("l-rs", edit.loanId)
        assertEquals("5", edit.newRate)
    }

    @Test fun `future total and interest queries project both fixed term and open ended loans using engine`() = runTest {
        val l = FakeLedger(today = java.time.LocalDate.of(2026, 12, 19))
        l.borrower("b1", "Rahul")
        l.borrower("b2", "Amit")
        l.loan("l1", "b1", 30_000, lending = "2026-12-17", rate = "4", type = com.daraza.app.domain.model.LoanType.FIXED_TERM, maturity = "2027-04-17")
        l.loan("l2", "b2", 5_000, lending = "2026-12-01", rate = "6")
        val q = LedgerQueryService(l)

        val june = java.time.LocalDate.of(2027, 6, 30)
        val out = q.answer(LedgerQuery.Outstanding(borrowerId = null, asOfDate = june))
        val b1Jun = (l.balanceOn("l1", june) as com.daraza.app.domain.error.DomainResult.Success).value
        val b1Mat = (l.balanceOn("l1", java.time.LocalDate.of(2027, 4, 17)) as com.daraza.app.domain.error.DomainResult.Success).value
        val b2Jun = (l.balanceOn("l2", june) as com.daraza.app.domain.error.DomainResult.Success).value
        assertEquals(
            com.daraza.app.util.CurrencyFormatter.formatInr((b1Jun.totalOutstanding + b2Jun.totalOutstanding).paise),
            out.lines.first { it.label == "Total by 30 Jun 2027" }.value,
        )
        assertEquals(
            com.daraza.app.util.CurrencyFormatter.formatInr((b1Mat.totalOutstanding + b2Jun.totalOutstanding).paise),
            out.lines.first { it.label == "If fixed loan(s) paid on due date" }.value,
        )
        assertTrue(out.facts.contains("Calculation date: Projected as of 30 Jun 2027"))

        val earn = q.answer(LedgerQuery.Interest(TimePeriod.ALL_TIME, borrowerId = null, asOfDate = june))
        assertEquals(
            com.daraza.app.util.CurrencyFormatter.formatInr((b1Jun.totalInterest + b2Jun.totalInterest).paise),
            earn.lines.first { it.label == "Projected interest by 30 Jun 2027" }.value,
        )
        assertEquals(
            com.daraza.app.util.CurrencyFormatter.formatInr((b1Mat.totalInterest + b2Jun.totalInterest).paise),
            earn.lines.first { it.label == "If fixed loan(s) paid on due date" }.value,
        )
        assertTrue(earn.facts.contains("Projected through 30 Jun 2027"))
    }
}
