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
import com.daraza.app.ai.intent.IntentSchema
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatProvider
import java.time.LocalDate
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
    private val settings: AiProviderSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.GEMINI))

    @Before fun seed() {
        ledger.borrower("b-rs", "Rahul Sharma"); ledger.borrower("b-pd", "Priya Das"); ledger.borrower("b-am", "Amit Roy")
        // Rahul: ₹5,000 at 2%/month from 2027-02-01, ₹1,000 repaid on 2027-02-20 (interest first: ₹70 interest by that date? computed by engine)
        ledger.loan("l-rs", "b-rs", 5_000, repayments = listOf(Fx.repayment("r1", "2027-02-20", 0, Fx.rs(1_000))))
        ledger.loan("l-pd", "b-pd", 10_000, lending = "2027-01-01", type = com.daraza.app.domain.model.LoanType.FIXED_TERM, maturity = "2027-02-01")
        ledger.loan("l-am", "b-am", 2_000, lending = "2027-02-10")
    }

    private fun engine(provider: ConversationProvider, localProvider: ConversationProvider? = null) =
        AssistantEngine(provider, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, localProvider)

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
        val provider = ScriptedProvider(text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""))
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

    @Test fun `chat provider defaults to local excludes sarvam and routes local and gemini`() = runTest {
        val defaultSettings = InMemoryAiProviderSettings()
        assertEquals(ChatProvider.LOCAL, defaultSettings.current().chatProvider)
        assertEquals(listOf(ChatProvider.LOCAL, ChatProvider.GEMINI), ChatProvider.entries.toList())

        val gemini = ScriptedProvider(text("""{"intent":"GENERAL_QUESTION","reply":"From Gemini"}"""))
        val local = ScriptedProvider(
            text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""),
            text("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}"""),
        )
        val eng = AssistantEngine(gemini, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), defaultSettings, { ledger.today }, local)

        val localProposal = eng.handle(user("Give Priya 5000 at 2% monthly")) as EngineResult.Proposal
        assertEquals("Create this loan?", localProposal.action.card.title)
        assertEquals(0, gemini.requests.size)
        assertEquals(1, local.requests.size)

        val guardedAnswer = eng.handle(user("How much does Rahul owe me?")) as EngineResult.Answer
        assertFalse(guardedAnswer.reworded)
        assertTrue(guardedAnswer.text.contains("Rahul Sharma currently owes you"))
        assertEquals(0, gemini.requests.size)
        assertEquals(2, local.requests.size)

        defaultSettings.setChatProvider(ChatProvider.GEMINI)

        val geminiReply = eng.handle(user("hello")) as EngineResult.Reply
        assertEquals("From Gemini", geminiReply.text)
        assertEquals(1, gemini.requests.size)
        assertEquals(2, local.requests.size)
    }

    @Test fun `local misclassified loan details on interest projection still calculates future interest`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_LOAN_DETAILS","entities":{"borrower_name":"Rahul"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val answer = eng.handle(user("Rahul Se Mujhe March 2027 Tak Kitna interest Milega")) as EngineResult.Answer
        assertFalse(answer.reworded)
        assertTrue(answer.lines.any { it.label.contains("31 Mar 2027") })
        assertEquals(1, local.requests.size)
    }

    @Test fun `pending loan question never echoes user and lent with return date parses cleanly`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"CLARIFICATION_REQUIRED","clarification_question":"Is this loan open-ended or a fixed loan?"}"""),
            text("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Sakshi","amount":20000,"date":"2027-06-01"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val pendingLoan = com.daraza.app.ai.action.CreateLoanAction(
            id = "p-1",
            borrowerId = null,
            newBorrowerName = "Sakshi",
            borrowerName = "Sakshi",
            principalPaise = 2_000_000L,
            lendingDate = "2027-03-01",
            rate = "3",
            ratePeriod = com.daraza.app.domain.model.InterestRatePeriod.MONTHLY,
            loanType = com.daraza.app.domain.model.LoanType.OPEN_ENDED,
            card = com.daraza.app.ai.action.ConfirmationCard("Create this loan?", emptyList()),
        )

        val clarify = eng.handle(user("is this loan open ended or a fixed loan"), pendingLoan) as EngineResult.Clarification
        assertTrue(clarify.question.contains("Open-ended") && clarify.question.contains("Sakshi"))
        assertTrue(clarify.choices.size >= 4)

        val switched = eng.resolve(clarify.choices[2].interpretation, "Make Fixed-term — 6 months", pendingProposal = pendingLoan) as EngineResult.Proposal
        val updatedLoan = switched.action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals(com.daraza.app.domain.model.LoanType.FIXED_TERM, updatedLoan.loanType)
        assertEquals("2027-09-01", updatedLoan.maturityDate)

        // Misclassified "i lent Sakshi 20000 rupees 3% interest and she will return it to me in first June 2027" with pending Sakshi asks update vs new
        val updateOrNew = eng.handle(
            user("i lent Sakshi 20000 rupees 3% interest and she will return it to me in first June 2027"),
            pendingLoan,
        ) as EngineResult.Clarification
        assertTrue(updateOrNew.question.contains("unconfirmed loan proposal"))
        assertTrue(updateOrNew.choices.any { it.label.contains("Update pending") })
        assertTrue(updateOrNew.choices.any { it.label.contains("separate new loan") })
    }

    @Test fun `local short month follow up keeps borrower interest topic and year from prior turn`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"month":"2027-04"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val history = listOf(
            AiChatMessage(ChatRole.USER, "how much interest I will gain from Priya in May 2027"),
            AiChatMessage(ChatRole.MODEL, "By 31 May 2027, you will earn ₹400.00 in interest from Priya Das."),
            AiChatMessage(ChatRole.USER, "what about April then"),
        )
        val answer = eng.handle(history) as EngineResult.Answer
        assertTrue(answer.text.contains("Priya Das"))
        assertTrue(answer.text.contains("30 Apr 2027"))
    }

    @Test fun `local when did borrower take loan misclassified as monthly summary still shows loan date`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-17", rate = "6")
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"month":"2026-12"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val answer = eng.handle(user("When did Laxmi took loan from me?")) as EngineResult.Answer
        assertTrue("Expected lending date in headline: ${answer.text}", answer.text.contains("17 Dec 2026"))
        assertTrue(answer.text.contains("Laxmi"))
    }

    @Test fun `local multi turn what if partial repayment asks when returned then simulates on chosen date`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2027-02-01", rate = "6")
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_LOAN_DETAILS","entities":{"borrower_name":"Laxmi"}}"""),
            text("""{"intent":"GET_MONTHLY_SUMMARY","entities":{}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)

        val askWhen = eng.handle(
            listOf(
                AiChatMessage(ChatRole.USER, "लक्ष्मी ने कब लोन लिया था"),
                AiChatMessage(ChatRole.MODEL, "Laxmi took 1 loan of ₹5,000.00 on 1 Feb 2027 (active). ₹5,280.00 is owed now."),
                AiChatMessage(ChatRole.USER, "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो"),
            ),
        ) as EngineResult.Clarification
        assertTrue(askWhen.question.contains("Laxmi") && askWhen.question.contains("₹2,000.00"))
        assertTrue(askWhen.choices.isNotEmpty())

        val askBasis = eng.handle(
            listOf(
                AiChatMessage(ChatRole.USER, "लक्ष्मी ने कब लोन लिया था"),
                AiChatMessage(ChatRole.MODEL, "Laxmi took 1 loan of ₹5,000.00 on 1 Feb 2027 (active). ₹5,280.00 is owed now."),
                AiChatMessage(ChatRole.USER, "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो"),
                AiChatMessage(ChatRole.MODEL, askWhen.question),
                AiChatMessage(ChatRole.USER, "15 Apr 2027"),
            ),
        ) as EngineResult.Clarification
        assertTrue(askBasis.question.contains("15 Apr 2027"))
        val answer = eng.resolve(askBasis.choices[0].interpretation) as EngineResult.Answer
        assertTrue("Expected simulation summary: ${answer.text}", answer.text.contains("What-if preview") && answer.text.contains("15 Apr 2027"))
        assertTrue(answer.lines.any { it.label.contains("Goes to principal") })
    }

    @Test fun `two named borrowers combined query sums only those two borrowers`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Priya","month":"2027-05"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val answer = eng.handle(user("what about Priya and Amit interest in May Combined")) as EngineResult.Answer
        assertTrue(answer.text.contains("Priya Das and Amit Roy"))
        assertTrue(answer.lines.any { it.label.startsWith("Priya Das") })
        assertTrue(answer.lines.any { it.label.startsWith("Amit Roy") })
        assertFalse(answer.lines.any { it.label.startsWith("Rahul") })
    }

    @Test fun `engine returns not configured when local chat provider is selected without local provider`() = runTest {
        val gemini = ScriptedProvider(text("""{"intent":"GENERAL_QUESTION","reply":"From Gemini"}"""))
        val eng = AssistantEngine(gemini, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, localProvider = null)
        settings.setChatProvider(ChatProvider.LOCAL)

        val failed = eng.handle(user("hello")) as EngineResult.Failed
        assertEquals(AiError.NotConfigured, failed.error)
        assertTrue(gemini.requests.isEmpty())
    }

    @Test fun `compact local prompt stays short and covers intent schema rules`() {
        val prompt = IntentSchema.compactLocalPrompt(LocalDate.of(2027, 12, 31), "Hindi")
        assertTrue("Expected compact prompt <= 1800 chars, was ${prompt.length}", prompt.length <= 1800)
        assertTrue(prompt.contains("2027-12-31"))
        assertTrue(prompt.contains("Hindi"))
        assertTrue(prompt.contains("CREATE_LOAN"))
        assertTrue(prompt.contains("GET_INTEREST_SUMMARY"))
        assertTrue(prompt.contains("CLARIFICATION_REQUIRED"))
        assertTrue(prompt.contains("borrower_name"))
    }

    @Test fun `intent parser extracts valid intent json even with surrounding prose or multiple braces`() {
        val messy = """Here is my answer: {"note":"ignore"} followed by {"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul","month":"2027-03","date":"2027-03-31"}} and some trailing prose."""
        val outcome = com.daraza.app.ai.intent.IntentParser.parse(messy)
        assertTrue(outcome is com.daraza.app.ai.intent.ParseOutcome.Parsed)
        val parsed = (outcome as com.daraza.app.ai.intent.ParseOutcome.Parsed).interpretation
        assertEquals(com.daraza.app.ai.intent.IntentType.GET_INTEREST_SUMMARY, parsed.intent)
        assertEquals("Rahul", parsed.entities.borrowerName)
        assertEquals("2027-03", parsed.entities.month)
        assertEquals("2027-03-31", parsed.entities.date)
    }

    @Test fun `local conversation prompt strips unrelated prior turns from self-contained messages`() {
        val standalone = "Maine Rekha ko ek percent byaaj per ₹2000 Udhar diye aur vah mujhe lautayegi ek August 2027 ko"
        val history = listOf(
            AiChatMessage(ChatRole.USER, "Meena Lakshmi ne kab loan liya"),
            AiChatMessage(ChatRole.MODEL, "No user named \"Meena Lakshmi\" found. Did you mean Laxmi?"),
            AiChatMessage(ChatRole.USER, standalone),
        )
        val promptForStandalone = com.daraza.app.ai.local.LocalConversationProvider.formatConversationPrompt(history)
        assertEquals(standalone, promptForStandalone)
        assertFalse(promptForStandalone.contains("Meena Lakshmi"))

        val followUpHistory = history.dropLast(1) + AiChatMessage(ChatRole.USER, "क्या अगर वह मुझे ₹2000 आगे ही लौटा दिया तो")
        val promptForFollowUp = com.daraza.app.ai.local.LocalConversationProvider.formatConversationPrompt(followUpHistory)
        assertTrue(promptForFollowUp.contains("Recent turns:"))
        assertTrue(promptForFollowUp.contains("Meena Lakshmi"))
    }

    @Test fun `local InvalidResponse falls back cleanly for projected interest query and explicit lending statement`() = runTest {
        ledger.borrower("b-lx", "Laxmi")
        ledger.loan("l-lx", "b-lx", 5_000, lending = "2026-12-01", rate = "6")
        settings.setChatProvider(ChatProvider.LOCAL)

        // When local model returns empty / InvalidResponse on a clear projected query, keyword fallback still answers accurately.
        val failingProvider = object : ConversationProvider {
            override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions) = AiResult.Failure(AiError.InvalidResponse)
            override suspend fun testConnection() = ConnectionResult.Connected
        }
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, failingProvider)

        val interestAns = eng.handle(user("from Laxmi how much we will I get interest till March 2027")) as EngineResult.Answer
        assertTrue(interestAns.text.contains("Laxmi"))
        assertTrue(interestAns.text.contains("31 Mar 2027"))

        // If a small model misclassifies an explicit "Udhar De" lending sentence into a query, IntentValidator recovers it cleanly.
        val askPeriod = IntentValidator(ledger, CountingIds()).validate(
            com.daraza.app.ai.intent.Interpretation(com.daraza.app.ai.intent.IntentType.GET_MONTHLY_SUMMARY),
            userText = "Maine Rekha ko 1% byaaj per ₹2000 Udhar De aur vah mujhe lautayegi ek August 2027 ko",
        ) as com.daraza.app.ai.action.Understanding.Clarify
        assertTrue(askPeriod.question.contains("1%"))
        val proposed = eng.resolve(askPeriod.choices[0].interpretation, fromChoice = true) as EngineResult.Proposal
        val loan = proposed.action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Rekha", loan.borrowerName)
        assertEquals(200_000L, loan.principalPaise)
        assertEquals("2027-08-01", loan.maturityDate)

        // Misclassified CREATE_LOAN from Gemma on a principal balance question must answer Laxmi's balance, not ask about 18% rate.
        val misclassifiedLocal = ScriptedProvider(
            text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":20000,"interest_rate":18}}"""),
        )
        val localEng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, misclassifiedLocal)
        val balAns = localEng.handle(user("how much principal amount will I get from Laxmi")) as EngineResult.Answer
        assertTrue(balAns.text.contains("Laxmi"))
        assertTrue(balAns.lines.any { it.label.contains("principal", ignoreCase = true) })

        // Local follow-ups "what about all" and "what about from all borrowers" never ask "How much did Laxmi pay?" and include all borrowers.
        val localAll = ScriptedProvider(
            text("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Laxmi"}}"""),
            text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Laxmi"}}"""),
        )
        val engAll = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, localAll)
        val multiHistory = listOf(
            AiChatMessage(ChatRole.USER, "By 30 Jun 2027 how much interest from Laxmi?"),
            AiChatMessage(ChatRole.MODEL, "By 30 Jun 2027, you will earn ₹2,090.00 in interest from Laxmi."),
            AiChatMessage(ChatRole.USER, "what about all"),
            AiChatMessage(ChatRole.MODEL, "By 30 Jun 2027, you will earn ₹2,090.00 in interest from Laxmi."),
            AiChatMessage(ChatRole.USER, "what about from all borrowers"),
        )
        val allAns = engAll.handle(multiHistory) as EngineResult.Answer
        assertTrue(allAns.text.contains("30 Jun 2027"))
        assertFalse(allAns.text.contains("from Laxmi"))
        assertTrue(allAns.lines.any { it.label.startsWith("Priya Das") })
        assertTrue(allAns.lines.any { it.label.startsWith("Laxmi") })

        // "Munch took 2000 rupees from me at 5% interest and he will return it on the next month first day" creates Munch's loan, never portfolio interest.
        val munchLocal = ScriptedProvider(
            text("""{"intent":"GET_INTEREST_SUMMARY","entities":{}}"""),
        )
        val engMunch = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, munchLocal)
        val munchAsk = engMunch.handle(user("Munch took 2000 rupees from me at 5% interest and he will return it on the next month first day")) as EngineResult.Clarification
        assertTrue(munchAsk.question.contains("5%"))
        val munchProposal = (engMunch.resolve(munchAsk.choices[0].interpretation, fromChoice = true) as EngineResult.Proposal).action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Munch", munchProposal.borrowerName)
        assertEquals(200_000L, munchProposal.principalPaise)
        assertEquals(java.time.YearMonth.from(ledger.today).plusMonths(1).atDay(1).toString(), munchProposal.maturityDate)

        // Even if the local model fails with InvalidResponse on a lending sentence with "interest", keyword routing hands off to CREATE_LOAN.
        val munchFallbackAsk = eng.handle(user("Munch took 2000 rupees from me at 5% interest and he will return it on the next month first day")) as EngineResult.Clarification
        assertTrue(munchFallbackAsk.question.contains("5%"))

        // Hindi colloquial "मेरे से ₹2000 लिए 5% ब्याज पर और वह मुझे अगले महीने ही लौटा देगा" also hands off cleanly to CREATE_LOAN.
        val hindiMunchAsk = eng.handle(user("मंथ्स ने मेरे से ₹2000 लिए 5% ब्याज पर और वह मुझे अगले महीने ही लौटा देगा")) as EngineResult.Clarification
        assertTrue(hindiMunchAsk.question.contains("5%"))
        val hindiProposal = (engMunch.resolve(hindiMunchAsk.choices[0].interpretation, fromChoice = true) as EngineResult.Proposal).action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("मंथ्स", hindiProposal.borrowerName)
        assertEquals(200_000L, hindiProposal.principalPaise)
        assertEquals(ledger.today.plusMonths(1).toString(), hindiProposal.maturityDate)

        // Screenshot regression: "I granted loan to Riya at rupees 5000 at 3% interest for month it's a compound interest and she will return it to me at 17th June 2027"
        val grantLocal = ScriptedProvider(
            text("""{"intent":"GET_BORROWER_DETAILS","entities":{"borrower_name":"Riya"}}"""),
            text("""{"intent":"ADD_BORROWER","entities":{"borrower_name":"Riya"}}"""),
            text("""{"intent":"UNKNOWN_INTENT","entities":{}}"""),
        )
        val grantSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.LOCAL))
        val engGrant = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), grantSettings, { ledger.today }, grantLocal)
        val grantPhrase = "I granted loan to Riya at rupees 5000 at 3% interest for month it's a compound interest and she will return it to me at 17th June 2027"
        val grantAsk1 = engGrant.handle(user(grantPhrase)) as EngineResult.Clarification
        assertTrue(grantAsk1.question.contains("added to the balance", ignoreCase = true))
        val grantAsk2 = engGrant.handle(user(grantPhrase)) as EngineResult.Clarification
        assertTrue(grantAsk2.question.contains("added to the balance", ignoreCase = true))
        val grantTypedProp = (engGrant.handle(
            listOf(
                AiChatMessage(ChatRole.USER, grantPhrase),
                AiChatMessage(ChatRole.MODEL, grantAsk2.question),
                AiChatMessage(ChatRole.USER, "quarterly"),
            ),
        ) as EngineResult.Proposal).action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Riya", grantTypedProp.borrowerName)
        assertEquals(500_000L, grantTypedProp.principalPaise)
        assertEquals(com.daraza.app.domain.model.InterestRatePeriod.MONTHLY, grantTypedProp.ratePeriod)
        assertEquals(com.daraza.app.domain.model.CompoundingFrequency.QUARTERLY, grantTypedProp.compounding)
        assertEquals("2027-06-17", grantTypedProp.maturityDate)

        // Hindi phonetic percent "चार परसेंट" replaces prompt-copied 18% from compactLocalPrompt.
        val promptLeakLocal = ScriptedProvider(
            text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":20000,"interest_rate":18,"interest_period":null,"loan_type":"FIXED_TERM","maturity_date":"2027-11-01"}}"""),
        )
        val engHindiPercent = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), grantSettings, { ledger.today }, promptLeakLocal)
        val askFourPercent = engHindiPercent.handle(user("मैं रिया को ₹2000 उधार दिए चार परसेंट ब्याज के और वह मुझे 10 दिसंबर 2027 को लौटा देगी")) as EngineResult.Clarification
        assertTrue(askFourPercent.question.contains("4%"))
        assertFalse(askFourPercent.question.contains("18%"))

        // Explicit forceHindi responds in pure Hindi (कर्ज़, नियत अवधि, अनिश्चित अवधि) even when app UI is English.
        val openLoanProvider = ScriptedProvider(
            text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000,"interest_rate":2,"interest_period":"MONTHLY"}}"""),
        )
        val engForcedHindi = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), grantSettings, { ledger.today }, openLoanProvider)
        val askTypeHindi = engForcedHindi.handle(user("I lent Riya 5000 at 2% monthly"), forceHindi = true) as EngineResult.Clarification
        assertTrue(askTypeHindi.question.contains("कर्ज़"))
        assertTrue(askTypeHindi.question.contains("अनिश्चित अवधि"))
        assertTrue(askTypeHindi.question.contains("नियत अवधि"))
        val propHindi = (engForcedHindi.resolve(askTypeHindi.choices[0].interpretation, fromChoice = true, forceHindi = true) as EngineResult.Proposal).action
        assertEquals("यह कर्ज़ बनाएँ?", propHindi.card.title)
        assertTrue(propHindi.card.rows.any { it.label == "कर्ज़ का प्रकार" && it.value == "अनिश्चित अवधि" })
    }

    @Test fun `local misclassified conceptual question and verbless ko loan recover via deterministic guards`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{}}"""),
            text("""{"intent":"GET_PROJECTED_TOTAL","entities":{"date":"2027-12-21"}}"""),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)

        val concept = eng.handle(user("what is the difference between simple and compound interest")) as EngineResult.Reply
        assertTrue("Expected conceptual explanation, got: ${concept.text}", concept.text.contains("Simple interest", ignoreCase = true))

        val compoundLoan = (eng.handle(user("Reema ko 10000 1.5% monthly compound quarterly due next year")) as EngineResult.Proposal).action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Reema", compoundLoan.borrowerName)
        assertEquals(1_000_000L, compoundLoan.principalPaise)
        assertEquals("1.5", compoundLoan.rate)
        assertEquals(com.daraza.app.domain.model.InterestRatePeriod.MONTHLY, compoundLoan.ratePeriod)
        assertEquals(com.daraza.app.domain.model.InterestCalculationType.COMPOUND, compoundLoan.calculationType)
        assertEquals(com.daraza.app.domain.model.CompoundingFrequency.QUARTERLY, compoundLoan.compounding)
        assertEquals(com.daraza.app.domain.model.LoanType.FIXED_TERM, compoundLoan.loanType)

        // Existing GENERAL_QUESTION reply for conceptual finance question is preserved rather than wiped.
        settings.setChatProvider(ChatProvider.GEMINI)
        val gem = ScriptedProvider(
            text("""{"intent":"GENERAL_QUESTION","reply":"Simple interest is only on the principal."}"""),
        )
        val engGem = AssistantEngine(gem, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)
        val gemReply = engGem.handle(user("what is simple interest?")) as EngineResult.Reply
        assertEquals("Simple interest is only on the principal.", gemReply.text)
    }

    @Test fun `local model negated non-payment hypothetical returns projected balance instead of asking repayment amount`() = runTest {
        settings.setChatProvider(ChatProvider.LOCAL)
        val local = ScriptedProvider(
            text("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Rahul"}}"""),
            text("sorry not json"),
            text("still not json"),
        )
        val eng = AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today }, local)

        val proj = eng.handle(user("if Rahul doesn't pays me till August 2027 how much she has to pay me")) as EngineResult.Answer
        assertTrue("Expected August 2027 projection, got: ${proj.text}", proj.text.contains("31 Aug 2027"))
        assertTrue("Expected assuming no repayments, got: ${proj.text}", proj.text.contains("assuming no repayments", ignoreCase = true))

        val recovered = eng.handle(user("if Rahul doesn't pays me till August 2027 how much he has to pay me")) as EngineResult.Answer
        assertTrue("Expected August 2027 projection on malformed fallback, got: ${recovered.text}", recovered.text.contains("31 Aug 2027"))
    }
}
