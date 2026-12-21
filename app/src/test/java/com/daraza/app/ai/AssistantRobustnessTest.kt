package com.daraza.app.ai

import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.KeywordIntent
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ConversationProvider
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Money
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The assistant must stay useful whatever model sits behind it: Gemini, or a small on-device model that copies example names,
 * forgets who was just discussed, or returns broken JSON. These tests replay those failures.
 */
class AssistantRobustnessTest {
    private val ledger = FakeLedger()
    private val settings: AiProviderSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.GEMINI))

    @Before fun seed() {
        ledger.borrower("b-lx", "Laxmi"); ledger.borrower("b-am", "Amit Roy")
        ledger.loan("l-lx", "b-lx", 1_000, lending = "2027-02-01", rate = "1", period = InterestRatePeriod.DAILY)
        ledger.loan("l-am", "b-am", 2_000, lending = "2027-02-10")
    }

    private fun engine(provider: ConversationProvider) =
        AssistantEngine(provider, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today })

    private fun user(t: String) = AiChatMessage(ChatRole.USER, t)
    private fun bot(t: String) = AiChatMessage(ChatRole.MODEL, t)

    /** Interest an open loan earns in the window [today, date], from the engine itself. */
    private suspend fun earned(loanId: String, date: java.time.LocalDate): Money {
        suspend fun total(d: java.time.LocalDate) = (ledger.balanceOn(loanId, d) as DomainResult.Success).value.let { it.totalInterest + it.interestPaid }
        return total(date) - total(ledger.today)
    }

    private fun EngineResult.answer() = this as EngineResult.Answer
    private fun EngineResult.Answer.line(label: String) = lines.first { it.label == label }.value

    // ------------------------------------------------------------------ the reported conversation

    @Test fun `interest per day is answered as a daily figure, not interest accrued so far`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Laxmi"}}"""))
        val r = engine(provider).handle(listOf(user("how much I'm getting interest rupees per day from Laxmi"))).answer()
        val perDay = com.daraza.app.util.CurrencyFormatter.formatInr(earned("l-lx", ledger.today.plusDays(1)).paise)
        assertEquals(perDay, r.line("Per day"))
        assertTrue(r.text.contains("Laxmi")); assertTrue(r.text.contains(perDay)); assertTrue(r.text.contains("per day"))
    }

    @Test fun `a follow-up that names nobody keeps the borrower just discussed even if the model invents a name`() = runTest {
        // The model copied the placeholder name "Asha" from its examples. Nobody said it, and it is not in the ledger.
        val provider = ScriptedProvider(text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Asha"}}"""))
        val history = listOf(
            user("how much I'm getting interest rupees per day from Laxmi"),
            bot("About ₹10.00 per day."),
            user("per month how much I'm getting?"),
        )
        val r = engine(provider).handle(history).answer()
        val perMonth = com.daraza.app.util.CurrencyFormatter.formatInr(earned("l-lx", ledger.today.plusMonths(1)).paise)
        assertEquals(perMonth, r.line("Per month"))
        assertTrue(r.text.contains("Laxmi")); assertFalse(r.text.contains("Asha")); assertTrue(r.text.contains("per month"))
    }

    @Test fun `what about another borrower repeats the per-day question instead of starting a what-if repayment`() = runTest {
        // The small model read "what about amit" as a what-if repayment and reused an amount from the last answer.
        val provider = ScriptedProvider(text("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Amit","amount":1000}}"""))
        val history = listOf(
            user("how much I'm getting interest rupees per day from Laxmi"),
            bot("Your open loans from Laxmi earn about ₹10.00 per day in interest."),
            user("what about amit"),
        )
        val r = engine(provider).handle(history).answer()
        val perDay = com.daraza.app.util.CurrencyFormatter.formatInr(earned("l-am", ledger.today.plusDays(1)).paise)
        assertEquals(perDay, r.line("Per day"))
        assertTrue(r.text.contains("Amit")); assertTrue(r.text.contains("per day"))
    }

    @Test fun `a real what-if repayment right after an interest question still goes to the what-if path`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Amit","amount":100000}}"""))
        val history = listOf(user("interest per day from Laxmi"), bot("About ₹10.00 per day."), user("what if amit returns 1000"))
        val r = engine(provider).handle(history)
        assertTrue("$r", !(r is EngineResult.Answer && r.lines.any { it.label == "Per day" }))
    }

    @Test fun `per week is a supported unit and a short follow-up keeps the borrower`() = runTest {
        // The model read "what about per week from amit" as a what-if repayment.
        val provider = ScriptedProvider(text("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Amit"}}"""))
        val history = listOf(user("what about amit per day interest"), bot("About ₹x per day."), user("what about per week from Amit"))
        val r = engine(provider).handle(history).answer()
        val perWeek = com.daraza.app.util.CurrencyFormatter.formatInr(earned("l-am", ledger.today.plusWeeks(1)).paise)
        assertEquals(perWeek, r.line("Per week"))
        assertTrue(r.text.contains("Amit")); assertTrue(r.text.contains("per week"))
        val hindi = engine(ScriptedProvider(text("""{"intent":"UNKNOWN_INTENT","entities":{}}"""))).handle(listOf(user("Amit से हर हफ्ते कितना ब्याज मिलेगा"))).answer()
        assertTrue(hindi.text.contains("per week"))
    }

    @Test fun `a model that returns no name at all works the same`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":null}}"""))
        val history = listOf(user("interest per day from Laxmi"), bot("About ₹10.00 per day."), user("per year?"))
        val r = engine(provider).handle(history).answer()
        assertTrue(r.text.contains("Laxmi")); assertTrue(r.text.contains("per year"))
    }

    // ------------------------------------------------------------------ phrasing and languages

    @Test fun `hinglish and hindi per-unit questions are understood even when the model says unknown`() = runTest {
        val unknown = """{"intent":"UNKNOWN_INTENT","entities":{}}"""
        val roz = engine(ScriptedProvider(text(unknown))).handle(listOf(user("Laxmi se roz ka kitna byaaj milta hai"))).answer()
        assertTrue(roz.text.contains("Laxmi")); assertTrue(roz.text.contains("per day"))
        val mahina = engine(ScriptedProvider(text(unknown))).handle(listOf(user("लक्ष्मी से हर महीने कितना ब्याज मिलेगा"))).answer()
        assertTrue(mahina.text.contains("per month"))
    }

    @Test fun `without a name the answer covers every open loan`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":null}}"""))
        val r = engine(provider).handle(listOf(user("how much interest do I earn per month in total"))).answer()
        val expected = earned("l-lx", ledger.today.plusMonths(1)) + earned("l-am", ledger.today.plusMonths(1))
        assertEquals(com.daraza.app.util.CurrencyFormatter.formatInr(expected.paise), r.line("Per month"))
        assertFalse(r.text.contains(" from "))
    }

    @Test fun `asking for the interest RATE is not mistaken for asking for earnings`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"GET_LOAN_DETAILS","entities":{"borrower_name":"Laxmi"}}"""))
        val r = engine(provider).handle(listOf(user("what is the interest rate per month on Laxmi's loan"))).answer()
        assertTrue(r.lines.none { it.label == "Per day" })
    }

    // ------------------------------------------------------------------ invented names never reach money records

    @Test fun `an invented name can never become a loan proposal`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Asha","principal":500000,"interest_rate":"2","interest_period":"MONTHLY"}}"""))
        val r = engine(provider).handle(listOf(user("lend 5000 at 2% per month")))
        assertFalse("a name nobody said must not produce a proposal: $r", r is EngineResult.Proposal)
    }

    @Test fun `a name the user really said is kept even when it is new`() = runTest {
        val provider = ScriptedProvider(text("""{"intent":"ADD_BORROWER","entities":{"borrower_name":"Meena"}}"""))
        val r = engine(provider).handle(listOf(user("add a borrower Meena")))
        assertTrue("$r", r is EngineResult.Proposal)
    }

    // ------------------------------------------------------------------ weak or broken models

    @Test fun `broken output twice still answers a plain read-only question`() = runTest {
        val provider = ScriptedProvider(text("Sorry, I cannot help with that."), text("{not json"))
        val r = engine(provider).handle(listOf(user("how much does Amit owe me"))).answer()
        assertTrue(r.text.contains("Amit"))
    }

    @Test fun `broken output never turns into a change to the ledger`() = runTest {
        val provider = ScriptedProvider(text("nonsense"), text("still nonsense"))
        val r = engine(provider).handle(listOf(user("Ravi ko 5000 diye")))
        assertTrue("$r", r is EngineResult.Failed)
    }

    @Test fun `keyword fallback only ever returns read-only intents`() {
        val phrases = listOf(
            "who owes me the most", "show overdue loans", "total lent", "interest from Laxmi", "kitna baaki hai", "repayment history of Amit",
            "सबसे ज़्यादा किस पर बकाया है", "ब्याज कितना हुआ", "अतिदेय लोन दिखाओ",
        )
        phrases.forEach { p ->
            val i = KeywordIntent.interpret(p)
            assertNotNull("'$p' should be understood", i)
            assertFalse("'$p' must stay read-only", i!!.intent.changesData)
            assertTrue(i.intent == IntentType.UNKNOWN_INTENT || i.intent.isQuery)
        }
        assertNull(KeywordIntent.interpret("hello there"))
        assertNull(KeywordIntent.interpret("   "))
    }

    // ------------------------------------------------------------------ small model garbles a new-loan sentence

    @Test fun `what the user typed beats the figures and name a small model returned`() = runTest {
        val garbled = """{"intent":"CREATE_LOAN","entities":{"borrower_name":"Maine Riya","principal":5000,"interest_rate":"2","rate_period":"MONTHLY","maturity_date":"2027-06-01"}}"""
        val said = "Maine Riya ko ₹20000 Udhar Diye 3% byaaj per aur vah Mujhe lautayegi 1 June 2027 ko"
        val first = engine(ScriptedProvider(text(garbled.replace(""","maturity_date":"2027-06-01"""", "")))).handle(listOf(user(said)))
        // The user never said per month / year, so Daraza asks instead of keeping the model's guess; the question carries the typed 3%.
        assertTrue((first as EngineResult.Clarification).question.contains("3%"))
        val second = engine(ScriptedProvider(text("""{"intent":"CLARIFICATION_REQUIRED","entities":{}}""")))
            .handle(listOf(user(said), bot(first.question), user("per month")))
        if (second is EngineResult.Clarification) error(second.question)
        val action = (second as EngineResult.Proposal).action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Riya", action.newBorrowerName)
        assertEquals(2_000_000L, action.principalPaise)
        assertEquals("3", action.rate)
        assertEquals("2027-06-01", action.maturityDate)
    }

    @Test fun `hinglish ek November 2027 with lending date and vague rate period resolves both dates accurately`() = runTest {
        val text = "Maine Riya ko 1 December 2026 ko ₹20000 Udhar 18% byaaj per aur vah mujhe lautaye ek November 2027 ko"
        val first = engine(ScriptedProvider(text("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Riya","principal":5000}}""")))
            .handle(listOf(user(text))) as EngineResult.Clarification
        assertTrue(first.question.contains("18%"))
        val second = engine(ScriptedProvider(text("""{"intent":"CLARIFICATION_REQUIRED","entities":{}}""")))
            .handle(listOf(user(text), bot(first.question), user("mahine ka"))) as EngineResult.Proposal
        val loan = second.action as com.daraza.app.ai.action.CreateLoanAction
        assertEquals("Riya", loan.newBorrowerName)
        assertEquals(2_000_000L, loan.principalPaise)
        assertEquals("18", loan.rate)
        assertEquals(InterestRatePeriod.MONTHLY, loan.ratePeriod)
        assertEquals("2026-12-01", loan.lendingDate)
        assertEquals("2027-11-01", loan.maturityDate)
    }

    @Test fun `hallucinated future date copied from prompt examples is ignored when user asked a plain rate query`() = runTest {
        val provider = ScriptedProvider(
            text("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Laxmi","month":"2028-05","date":"2028-05-31"}}"""),
        )
        val r = engine(provider).handle(listOf(user("Laxmi se har mahine kitna byaaj milega"))).answer()
        val perMonth = com.daraza.app.util.CurrencyFormatter.formatInr(earned("l-lx", ledger.today.plusMonths(1)).paise)
        assertEquals(perMonth, r.line("Per month"))
        assertFalse(r.text.contains("2028"))
    }
}
