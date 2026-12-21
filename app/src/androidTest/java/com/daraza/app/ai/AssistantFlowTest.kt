package com.daraza.app.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.ai.action.ActionStatus
import com.daraza.app.ai.conversation.MessageKind
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AudioResult
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.feature.ViewModelTestBase
import com.daraza.app.feature.assistant.AssistantEvent
import com.daraza.app.feature.assistant.AssistantUiState
import com.daraza.app.feature.assistant.AssistantViewModel
import com.daraza.app.feature.assistant.Phase
import com.daraza.app.feature.assistant.SpeechNote
import com.daraza.app.util.CurrencyFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The whole conversational pipeline on a real device: scripted Gemini, REAL engine, REAL repositories, REAL Room. */
@RunWith(AndroidJUnit4::class)
class AssistantFlowTest : ViewModelTestBase() {
    private lateinit var t: TestAi
    private val geminiKey = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"

    @Before fun aiSetUp() {
        t = TestAiFactory.build(context, db, repos, clock, today)
        run {
            t.services.settings.setChatProvider(ChatProvider.GEMINI)
            t.services.saveKey(ProviderId.GEMINI, geminiKey)
            t.services.saveKey(ProviderId.SARVAM, "sarvam-key-0123456789")
        }
    }

    private fun vm() = track(AssistantViewModel(t.services))
    private fun AssistantViewModel.msgs(kind: MessageKind) = state.value.messages.filter { it.kind == kind }
    private fun AssistantViewModel.await(cond: (AssistantUiState) -> Boolean) = state.awaitState(cond)

    private fun createLoanJson(name: String = "Priya", principal: Int = 5000, rate: Int = 2) =
        """{"intent":"CREATE_LOAN","entities":{"borrower_name":"$name","principal":$principal,"interest_rate":$rate,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""

    private fun repayJson(name: String, amount: Int) = """{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"$name","amount":$amount}}"""

    private fun ledgerCounts() = listOf("borrowers", "loans", "repayments", "financial_transactions", "interest_configurations").map { count(it) }

    @Test fun freshDefaultProviderIsLocalAndNeedsLoadedModelUntilSwitched() {
        val localDefault = TestAiFactory.build(context, db, repos, clock, today)
        assertEquals(ChatProvider.LOCAL, run { localDefault.services.settings.current() }.chatProvider)
        val freshVm = track(AssistantViewModel(localDefault.services))
        val s = freshVm.await { it.chatProvider == ChatProvider.LOCAL }
        assertFalse(s.assistantReady)
        assertNotNull(s.recommendedLocalModel)
    }

    // ---------------------------------------------------------------- creating a loan

    @Test fun loanIsCreatedOnlyAfterConfirmation() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val vm = vm()
        vm.onPromptSelected("Give Priya ₹5,000 at 2% monthly interest.")
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals(Phase.WAITING_CONFIRMATION, s.phase)
        assertEquals(0, count("loans")); assertEquals(0, count("financial_transactions")) // nothing before Confirm
        val card = s.messages.single { it.kind == MessageKind.PROPOSAL }.action!!.card
        assertEquals("Create this loan?", card.title)
        assertEquals("₹5,000.00", card.rows.first { it.label == "Amount lent" }.value)

        val id = s.messages.single { it.kind == MessageKind.PROPOSAL }.id
        vm.onConfirm(id)
        val done = vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(1, count("loans")); assertEquals(1, count("borrowers"))
        assertEquals(ActionStatus.EXECUTED.name, done.messages.single { it.kind == MessageKind.PROPOSAL }.status)
        val loan = run { repos.loans.observeLoans().first().single() }
        assertEquals(rs(5_000), loan.principal.paise)
        val owed = balance(loan.id, "2027-12-31").totalOutstanding
        assertTrue(done.messages.single { it.kind == MessageKind.RESULT }.text.contains(CurrencyFormatter.formatInr(owed.paise)))
        assertEquals(loan.id, done.messages.single { it.kind == MessageKind.RESULT }.loanId)
    }

    @Test fun confirmingTwiceNeverDuplicates() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        val id = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }.id
        vm.onConfirm(id); vm.onConfirm(id); vm.onConfirm(id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        vm.onConfirm(id)
        Thread.sleep(300)
        assertEquals(1, count("loans")); assertEquals(1, count("financial_transactions")); assertEquals(1, vm.msgs(MessageKind.RESULT).size)
    }

    @Test fun cancellingChangesNothing() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        val id = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }.id
        val before = ledgerCounts()
        vm.onCancelAction(id)
        val s = vm.await {
            it.messages.any { m -> m.status == ActionStatus.CANCELLED.name } &&
                it.messages.lastOrNull()?.kind == MessageKind.ASSISTANT
        }
        assertEquals(before, ledgerCounts()); assertEquals(Phase.IDLE, s.phase)
        assertTrue(s.messages.last().text.contains("haven't saved anything"))
        vm.onConfirm(id) // a cancelled proposal cannot be confirmed afterwards
        Thread.sleep(200)
        assertEquals(0, count("loans"))
    }

    @Test fun editingBeforeConfirmationReplacesTheProposal() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        val first = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        vm.onEdit(first.id) { it.copy(principalPaise = rs(7_500), rate = "3") }
        val s = vm.await { it.messages.count { m -> m.kind == MessageKind.PROPOSAL } == 2 }
        val proposals = s.messages.filter { it.kind == MessageKind.PROPOSAL }
        assertEquals(ActionStatus.SUPERSEDED.name, proposals[0].status); assertEquals(ActionStatus.PENDING.name, proposals[1].status)
        assertEquals("₹7,500.00", proposals[1].action!!.card.rows.first { it.label == "Amount lent" }.value)
        assertEquals(0, count("loans"))
        vm.onConfirm(proposals[0].id) // the replaced one is dead
        Thread.sleep(200); assertEquals(0, count("loans"))
        vm.onConfirm(proposals[1].id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(rs(7_500), run { repos.loans.observeLoans().first().single() }.principal.paise)
    }

    @Test fun anInvalidEditIsExplainedAndTheOriginalSurvives() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        val first = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        vm.onEdit(first.id) { it.copy(principalPaise = 0) }
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }
        assertEquals(ActionStatus.PENDING.name, s.messages.single { it.kind == MessageKind.PROPOSAL }.status)
        assertTrue(s.messages.last().text.contains("isn't valid") || s.messages.last().text.contains("greater than zero"))
    }

    @Test fun anUnknownBorrowerIsCreatedWithTheLoanExactlyOnce() {
        t.gemini.reply(createLoanJson("Zubin"))
        val vm = vm()
        vm.onPromptSelected("lend Zubin 5000")
        val p = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        assertTrue(p.action!!.card.notes.single().contains("new borrower"))
        assertEquals(0, count("borrowers"))
        vm.onConfirm(p.id); vm.onConfirm(p.id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(1, count("borrowers")); assertEquals(1, count("loans"))
    }

    // ---------------------------------------------------------------- ambiguity

    @Test fun sameNamedBorrowersAreNeverGuessed() {
        run { repos.borrowers.createBorrower(NewBorrower("Rahul Sharma", phoneNumber = "+919800011111")); repos.borrowers.createBorrower(NewBorrower("Rahul Verma", phoneNumber = "+919800022222")) }
        t.gemini.reply(createLoanJson("Rahul"))
        val vm = vm()
        vm.onPromptSelected("lend Rahul 5000 at 2%")
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }
        val choices = s.messages.single { it.kind == MessageKind.CHOICES }
        assertEquals(2, choices.choices.size); assertTrue(choices.choices[0].contains("Rahul Sharma") && choices.choices[1].contains("Rahul Verma"))
        assertEquals(0, count("loans")); assertTrue(s.messages.none { it.kind == MessageKind.PROPOSAL })
        vm.onChoice(choices.id, 1)
        val after = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals("Rahul Verma (new)".removeSuffix(" (new)"), after.messages.single { it.kind == MessageKind.PROPOSAL }.action!!.card.rows.first { it.label == "Borrower" }.value)
        assertEquals(1, t.gemini.requests.size) // choosing needed no new model call
        assertEquals(0, count("loans"))
    }

    @Test fun severalLoansForOneBorrowerAreNeverChosenSilently() {
        val b = borrower("Amit Roy")
        val l1 = loan(2_000, "2027-11-01", borrowerId = b.id); val l2 = loan(8_000, "2027-12-01", borrowerId = b.id)
        t.gemini.reply(repayJson("Amit Roy", 500))
        val vm = vm()
        vm.onPromptSelected("Amit paid me 500")
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }
        val c = s.messages.single { it.kind == MessageKind.CHOICES }
        assertEquals(2, c.choices.size); assertEquals(0, count("repayments"))
        vm.onChoice(c.id, 1)
        val basisAsk = vm.await { s2 -> s2.messages.count { it.kind == MessageKind.CHOICES } == 2 }.messages.last { it.kind == MessageKind.CHOICES }
        assertEquals(2, basisAsk.choices.size)
        vm.onChoice(basisAsk.id, 0)
        val p = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        vm.onConfirm(p.id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(0, run { repos.repayments.getRepayments(l1.id).getOrThrow() }.size)
        assertEquals(1, run { repos.repayments.getRepayments(l2.id).getOrThrow() }.size)
    }

    @Test fun whatIfRepaymentAsksWhenThenSimulatesWithoutWriting() {
        val b = borrower("Laxmi")
        loan(5_000, "2027-12-01", rate = "6", borrowerId = b.id)
        t.gemini.reply("""{"intent":"SIMULATE_REPAYMENT","entities":{"borrower_name":"Laxmi","amount":2000}}""")
        val vm = vm()
        vm.onPromptSelected("What if Laxmi returns ₹2000?")
        val ask = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }.messages.single { it.kind == MessageKind.CHOICES }
        assertTrue(ask.choices.any { it.contains("In 1 month") })
        assertEquals(0, count("repayments"))

        // Tapping "In 1 month" -> asks remaining vs full original amount -> tapping Remaining simulates on real LendingService with zero DB writes
        vm.onChoice(ask.id, 1)
        val askBasis = vm.await { it.messages.count { m -> m.kind == MessageKind.CHOICES } == 2 }.messages.last { it.kind == MessageKind.CHOICES }
        assertTrue(askBasis.choices[0].contains("Remaining") && askBasis.choices[1].contains("Full"))
        vm.onChoice(askBasis.id, 0)
        val ans = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }.messages.single { it.kind == MessageKind.ANSWER }
        assertTrue(ans.lines.any { it.label.contains("Goes to principal") })
        assertTrue(ans.lines.any { it.label.contains("Owed 1 month later") })
        assertEquals(0, count("repayments"))
    }

    @Test fun partialRepaymentChoosingFullOriginalPrincipalAppliesFullPrincipalBasisGoingForward() {
        val b = borrower("Laxmi")
        val l = loan(5_000, "2027-12-01", rate = "6", borrowerId = b.id)
        t.gemini.reply("""{"intent":"GET_MONTHLY_SUMMARY","entities":{"time_period":"THIS_MONTH"}}""")
        val vm = vm()
        vm.onPromptSelected("Laxmi Ne Mujhe ₹2000 Diye Hain ISI mahine ko")
        val askDate = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }.messages.single { it.kind == MessageKind.CHOICES }
        vm.onChoice(askDate.id, 0) // Today (2027-12-31 -> 29/30 mo in 30E/360 = ₹290 interest accrued, ₹1,710 principal paid, ₹3,290 remaining principal)
        val askBasis = vm.await { it.messages.count { m -> m.kind == MessageKind.CHOICES } == 2 }.messages.last { it.kind == MessageKind.CHOICES }
        vm.onChoice(askBasis.id, 1) // Full original amount (₹5,000)
        val p = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        vm.onConfirm(p.id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }

        // 1 month after 2027-12-31 (30/30 in 30E/360): remaining principal is ₹3,290, and 6% interest accrues on full ₹5,000 = ₹300 (total ₹3,590)
        val oneMonthAfter = balance(l.id, "2028-01-31")
        assertEquals(rs(3_290), oneMonthAfter.outstandingPrincipal.paise)
        assertEquals(rs(300), oneMonthAfter.totalInterest.paise)
        assertEquals(rs(3_590), oneMonthAfter.totalOutstanding.paise)
    }

    // ---------------------------------------------------------------- repayments and consistency

    @Test fun partialRepaymentsUseTheEngineAllocationAndStayConsistent() {
        val l = loan(10_000, "2027-11-01", rate = "2")
        val vm = vm()
        var lastOwed = balance(l.id, "2027-12-31").totalOutstanding.paise
        for (amount in listOf(1_500, 2_000)) {
            t.gemini.reply(repayJson("Rahul", amount))
            vm.onPromptSelected("Rahul paid $amount")
            val prevChoices = vm.state.value.messages.count { it.kind == MessageKind.CHOICES }
            val askBasis = vm.await { s -> s.messages.count { it.kind == MessageKind.CHOICES } == prevChoices + 1 }.messages.last { it.kind == MessageKind.CHOICES }
            val before = vm.state.value.messages.count { it.kind == MessageKind.PROPOSAL }
            vm.onChoice(askBasis.id, 0) // Remaining balance
            val p = vm.await { s -> s.messages.count { it.kind == MessageKind.PROPOSAL } == before + 1 }.messages.last { it.kind == MessageKind.PROPOSAL }
            val preview = run { repos.repayments.previewRepayment(com.daraza.app.domain.model.NewRepayment(l.id, com.daraza.app.domain.model.Money(rs(amount.toLong())), today)).getOrThrow() }
            assertEquals(CurrencyFormatter.formatInr(preview.toInterest.paise), p.action!!.card.rows.first { it.label == "Goes to interest" }.value)
            assertEquals(CurrencyFormatter.formatInr(preview.remainingTotal.paise), p.action!!.card.rows.first { it.label == "Still owed afterwards" }.value)
            vm.onConfirm(p.id)
            vm.await { s -> s.messages.any { it.kind == MessageKind.RESULT && it.createdAt > p.createdAt } && s.phase != Phase.EXECUTING }
            val owed = balance(l.id, "2027-12-31").totalOutstanding.paise
            assertEquals(lastOwed - rs(amount.toLong()), owed) // partial payments reduce what is owed by exactly what was paid (same day)
            lastOwed = owed
        }
        val reps = run { repos.repayments.getRepayments(l.id).getOrThrow() }
        assertEquals(2, reps.size)
        reps.forEach { assertEquals(it.amount.paise, it.allocationToInterest.paise + it.allocationToPrincipal.paise) }
    }

    @Test fun aRepaymentThatNoLongerFitsFailsCleanlyAtConfirmTime() {
        val l = loan(1_000, "2027-12-01", rate = "1")
        t.gemini.reply(repayJson("Rahul", 600))
        val vm = vm()
        vm.onPromptSelected("Rahul paid 600")
        val askBasis = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }.messages.single { it.kind == MessageKind.CHOICES }
        vm.onChoice(askBasis.id, 0)
        val p = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        repay(l.id, 900, "2027-12-31") // the situation changes before the user confirms
        vm.onConfirm(p.id)
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.ERROR } }
        assertTrue(s.messages.last().text.contains("Nothing was saved"))
        assertEquals(1, run { repos.repayments.getRepayments(l.id).getOrThrow() }.size)
        assertEquals(ActionStatus.PENDING.name, s.messages.first { it.kind == MessageKind.PROPOSAL }.status)
    }

    // ---------------------------------------------------------------- questions never write

    @Test fun readOnlyQuestionsLeaveTheDatabaseUntouched() {
        val l = loan(10_000, "2027-11-01", rate = "2")
        val owed = CurrencyFormatter.formatInr(balance(l.id, "2027-12-31").totalOutstanding.paise)
        val before = ledgerCounts()
        t.gemini.reply("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}""")
        t.gemini.reply("Rahul currently owes you $owed, including interest.")
        val vm = vm()
        vm.onPromptSelected("How much does Rahul owe me?")
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }
        val answer = s.messages.single { it.kind == MessageKind.ANSWER }
        assertTrue(answer.text.contains(owed)); assertTrue(answer.lines.any { it.value == owed })
        assertEquals(before, ledgerCounts())
        // privacy: the second request carried only this borrower's facts
        val facts = t.gemini.requests[1].single().text
        assertTrue(facts.contains("Rahul")); assertFalse(facts.contains("phone"))
    }

    @Test fun aHallucinatedAmountNeverReachesTheScreen() {
        loan(10_000, "2027-11-01", rate = "2")
        t.gemini.reply("""{"intent":"GET_TOTAL_LENT"}""")
        t.gemini.reply("You have lent ₹77,777 in total.")
        val vm = vm()
        vm.onPromptSelected("how much have I lent")
        val a = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }.messages.single { it.kind == MessageKind.ANSWER }
        assertFalse(a.text.contains("77,777")); assertTrue(a.text.contains("₹10,000.00"))
    }

    // ---------------------------------------------------------------- failures

    @Test fun anAiFailureLeavesTheLedgerAloneAndRetryWorks() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        val before = ledgerCounts()
        t.gemini.fail(AiError.Timeout)
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        val s = vm.await { it.phase == Phase.ERROR }
        val err = s.messages.last { it.kind == MessageKind.ERROR }
        assertEquals(AiError.Timeout, err.error); assertEquals(before, ledgerCounts())
        t.gemini.reply(createLoanJson())
        vm.retry(err.id)
        val after = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals(Phase.WAITING_CONFIRMATION, after.phase)
        assertTrue(after.messages.none { it.kind == MessageKind.ERROR })
        assertEquals(1, after.messages.count { it.kind == MessageKind.USER }) // retry did not duplicate the user's message
        assertEquals(before, ledgerCounts())
    }

    @Test fun sendingAnotherMessageAfterAServerErrorHidesTheOldError() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.fail(AiError.Server(503))
        val vm = vm()
        vm.onPromptSelected("loan to Priya")
        vm.await { it.phase == Phase.ERROR && it.messages.lastOrNull()?.error == AiError.Server(0) }

        t.gemini.reply(createLoanJson())
        vm.onPromptSelected("loan to Priya")
        val after = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals(Phase.WAITING_CONFIRMATION, after.phase)
        assertTrue(after.messages.none { it.kind == MessageKind.ERROR })
    }

    @Test fun invalidKeyIsReportedAndSettingsStopClaimingConnected() {
        run { t.services.settings.setStatus(ProviderId.GEMINI, com.daraza.app.ai.provider.ProviderStatus.CONNECTED, 1L) }
        t.gemini.fail(AiError.InvalidApiKey)
        val vm = vm()
        vm.onPromptSelected("hello")
        vm.await { it.phase == Phase.ERROR }
        assertEquals(com.daraza.app.ai.provider.ProviderStatus.INVALID_KEY, run { t.services.status(ProviderId.GEMINI) })
    }

    @Test fun withoutAGeminiKeyNothingIsSentAndTheUserIsToldWhy() {
        run { t.services.deleteKey(ProviderId.GEMINI) }
        val vm = vm()
        vm.await { !it.geminiReady }
        vm.onPromptSelected("hello")
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.ERROR } }
        assertEquals(AiError.NotConfigured, s.messages.last().error); assertTrue(t.gemini.requests.isEmpty())
    }

    @Test fun connectingGeminiAfterNotConfiguredAutomaticallyAnswersTheWaitingMessage() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")); t.services.deleteKey(ProviderId.GEMINI) }
        val vm = vm()
        vm.await { !it.geminiReady }
        vm.onPromptSelected("Give Priya ₹5,000 at 2% monthly interest.")
        vm.await { it.phase == Phase.ERROR && it.messages.lastOrNull()?.error == AiError.NotConfigured }

        vm.onScreenStopped()
        run {
            t.services.saveKey(ProviderId.GEMINI, geminiKey)
            t.services.testConnection(ProviderId.GEMINI)
        }
        Thread.sleep(200)
        assertTrue(t.gemini.requests.isEmpty()) // waits until Assistant is back on screen

        t.gemini.reply(createLoanJson())
        vm.onScreenResumed()
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals(Phase.WAITING_CONFIRMATION, s.phase)
        assertTrue(s.geminiReady)
        assertEquals(1, s.messages.count { it.kind == MessageKind.USER })
        assertTrue(s.messages.none { it.kind == MessageKind.ERROR })
        assertEquals(1, t.gemini.requests.size)
    }

    @Test fun invalidKeyErrorDoesNotAutoRetryUntilKeyIsReplaced() {
        run { t.services.settings.setStatus(ProviderId.GEMINI, com.daraza.app.ai.provider.ProviderStatus.CONNECTED, 1L) }
        t.gemini.fail(AiError.InvalidApiKey)
        val vm = vm()
        vm.onPromptSelected("hello")
        val failed = vm.await { it.phase == Phase.ERROR && !it.geminiReady }
        assertEquals(1, t.gemini.requests.size)
        assertEquals(AiError.InvalidApiKey, failed.messages.last().error)

        vm.onScreenStopped(); vm.onScreenResumed()
        Thread.sleep(200)
        assertEquals(1, t.gemini.requests.size) // never loops with an invalid key

        vm.onScreenStopped()
        run { t.services.saveKey(ProviderId.GEMINI, geminiKey) }
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"Ready now."}""")
        vm.onScreenResumed()
        val recovered = vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }
        assertEquals("Ready now.", recovered.messages.last().text)
        assertTrue(recovered.messages.none { it.kind == MessageKind.ERROR })
        assertEquals(2, t.gemini.requests.size)
    }

    @Test fun aPastedApiKeyIsNeitherSentNorStored() {
        val vm = vm()
        val events = mutableListOf<AssistantEvent>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch2 { vm.eventFlow.collect { events += it } }
        vm.onInputChange("my key is $geminiKey ok?")
        vm.onSend()
        Thread.sleep(300)
        job.cancel()
        assertTrue(t.gemini.requests.isEmpty()); assertNull(run { t.services.conversations.latestConversationId() })
        assertEquals(listOf<AssistantEvent>(AssistantEvent.LooksLikeApiKey), events); assertEquals("", vm.state.value.input)
    }

    // ---------------------------------------------------------------- history

    @Test fun conversationsPersistAcrossRestartsAndCanBeDeleted() {
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        t.gemini.reply(createLoanJson())
        val first = vm()
        first.onPromptSelected("loan to Priya")
        val p = first.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }

        val second = vm() // a "restarted" screen: the proposal and chat are still there, still pending, still safe to confirm
        val restored = second.await { it.messages.isNotEmpty() }
        assertEquals(listOf(MessageKind.USER, MessageKind.PROPOSAL), restored.messages.map { it.kind })
        assertEquals(ActionStatus.PENDING.name, restored.messages[1].status)
        second.onConfirm(p.id)
        second.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(1, count("loans"))

        val convId = run { t.services.conversations.latestConversationId()!! }
        second.deleteConversation(convId)
        second.await { it.messages.isEmpty() }
        assertEquals(0, count("conversations")); assertEquals(0, count("conversation_messages"))
        assertEquals(1, count("loans")) // deleting a chat never touches the ledger
    }

    @Test fun aNewConversationStartsEmptyAndHistoryListsBoth() {
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"Simple interest is only on the principal."}""")
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"Compound interest is on principal plus interest."}""")
        val vm = vm()
        vm.onPromptSelected("what is simple interest?")
        vm.await { it.messages.size == 2 }
        vm.newConversation()
        vm.await { it.messages.isEmpty() }
        vm.onPromptSelected("what is compound interest?")
        vm.await { it.messages.size == 2 }
        val list = vm.conversations.awaitState { it.size == 2 }
        assertEquals(setOf("what is simple interest?", "what is compound interest?"), list.map { it.title }.toSet())
        vm.openConversation(list.first { it.title.startsWith("what is simple") }.id)
        assertEquals("what is simple interest?", vm.await { it.messages.size == 2 && it.messages[0].text.startsWith("what is simple") }.messages[0].text)
    }

    @Test fun contextSentToGeminiIsTheConversationText() {
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Priya"},"missing_fields":["principal"],"clarification_question":"How much money would you like to lend Priya?"}""")
        t.gemini.reply(createLoanJson())
        run { repos.borrowers.createBorrower(NewBorrower("Priya Das")) }
        val vm = vm()
        vm.onPromptSelected("Give Priya some money")
        vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }
        assertTrue(vm.state.value.messages.last().text.contains("How much money"))
        vm.onPromptSelected("5000 at 2% monthly")
        vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        val sent = t.gemini.requests[1].map { it.text }
        assertEquals(listOf("Give Priya some money", "How much money would you like to lend Priya?", "5000 at 2% monthly"), sent)
    }

    // ---------------------------------------------------------------- voice input (Stage 4.1)

    private fun AssistantViewModel.listen() { startVoice(); await { it.phase == Phase.LISTENING } }

    @Test fun heardTextLandsInTheBoxForReviewAndIsNeverSentByItself() {
        val vm = vm()
        vm.listen()
        t.voice.hear("Rahul ko five"); t.voice.hear("Rahul ko five thousand")
        val live = vm.await { it.partialText == "Rahul ko five thousand" }
        assertEquals(Phase.LISTENING, live.phase); assertTrue(live.input.isEmpty()) // partial words are shown, not placed in the box
        assertTrue(t.gemini.requests.isEmpty() && live.messages.isEmpty())
        vm.stopVoice(); assertEquals(1, t.voice.stopCount)
        t.voice.finalText("Rahul ko five thousand rupaye diye")
        val s = vm.await { it.input.isNotEmpty() }
        assertEquals("Rahul ko five thousand rupaye diye", s.input); assertTrue(s.checkingTranscript); assertEquals(Phase.IDLE, s.phase)
        assertEquals("Rahul ko five thousand rupaye diye", s.heardText)
        assertTrue(t.gemini.requests.isEmpty()); assertTrue(s.messages.isEmpty()); assertEquals(0, count("loans"))
    }

    @Test fun theOriginalTranscriptSurvivesEditingAndCanBeRestored() {
        val vm = vm(); vm.listen()
        t.voice.finalText("Rahul ko pach hazaar diye")
        vm.await { it.input.isNotEmpty() }
        vm.onInputChange("Rahul ko paanch hazaar rupaye diye")
        val edited = vm.await { it.canEditHeard }
        assertEquals("Rahul ko pach hazaar diye", edited.heardText)
        vm.useHeardText()
        assertEquals("Rahul ko pach hazaar diye", vm.await { !it.canEditHeard }.input)
        vm.onInputChange("Rahul ko paanch hazaar rupaye diye")
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"ok"}""")
        vm.onSend()
        val sent = vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }.messages.first { it.kind == MessageKind.USER }
        assertEquals("Rahul ko paanch hazaar rupaye diye", sent.text) // what the user approved is what is sent...
        assertEquals("Rahul ko pach hazaar diye", sent.heard) // ...and what was originally heard is kept alongside it
        assertEquals("Rahul ko paanch hazaar rupaye diye", t.gemini.requests.first().single().text)
    }

    @Test fun hinglishGoesToGeminiVerbatimAndStillNeedsConfirmation() {
        run { repos.borrowers.createBorrower(NewBorrower("Rahul")) }
        val vm = vm(); vm.listen()
        val spoken = "Rahul ko पाँच हज़ार rupaye udhaar diye, 2 percent monthly"
        t.voice.finalText(spoken); vm.await { it.input == spoken }
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""")
        vm.onSend()
        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        assertEquals(spoken, t.gemini.requests.first().single().text) // mixed script reaches Gemini exactly as recognised: no translation, no transliteration
        assertEquals(0, count("loans")); assertEquals(Phase.WAITING_CONFIRMATION, s.phase)
        vm.onConfirm(s.messages.single { it.kind == MessageKind.PROPOSAL }.id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(1, count("loans"))
    }

    @Test fun whatWasHeardBeforeAFailureIsKeptNotDropped() {
        val vm = vm(); vm.listen()
        t.voice.fail(com.daraza.app.ai.speech.SpeechError.Network, heardSoFar = "Suresh ne teen hazaar")
        val s = vm.await { it.recordingNotice != null }
        assertEquals(com.daraza.app.ai.speech.SpeechError.Network, s.recordingNotice!!.error); assertTrue(s.recordingNotice!!.canRetry)
        assertEquals("Suresh ne teen hazaar", s.input); assertTrue(s.checkingTranscript)
        assertTrue(t.gemini.requests.isEmpty())
    }

    @Test fun anUnrecognisedAttemptCanBeRetriedOrTypedInstead() {
        val vm = vm(); vm.listen()
        t.voice.fail(com.daraza.app.ai.speech.SpeechError.NoMatch)
        val s = vm.await { it.recordingNotice != null }
        assertTrue(s.recordingNotice!!.canRetry); assertEquals("", s.input)
        vm.retryVoice()
        vm.await { it.phase == Phase.LISTENING && it.recordingNotice == null }
        assertEquals(2, t.voice.requests.size)
        // manual typing is never blocked by a voice failure
        t.voice.cancel(); vm.await { it.phase == Phase.IDLE }
        vm.onInputChange("typed instead"); assertTrue(vm.await { it.canSend }.canSend)
    }

    @Test fun theRequestCarriesTheUsersEngineLanguageAndFallbackChoices() {
        run { t.services.settings.setVoice { it.copy(speechLanguage = "bn-IN", recognition = com.daraza.app.ai.speech.RecognitionPreference.PREFER_ON_DEVICE, allowSarvamFallback = true, replyLanguage = "hi-IN") } }
        val vm = vm(); vm.listen()
        val r = t.voice.requests.single()
        assertEquals("bn-IN", r.language); assertEquals(com.daraza.app.ai.speech.RecognitionPreference.PREFER_ON_DEVICE, r.preference); assertTrue(r.allowSarvamFallback); assertEquals("hi-IN", r.replyLanguage)
    }

    @Test fun anErrorMessageCanRetryWithAnotherEngineOnlyWhenTheUserTapsIt() {
        t.voice.caps = t.voice.caps.copy(sarvamConfigured = true)
        val vm = vm(); vm.listen()
        t.voice.fail(com.daraza.app.ai.speech.SpeechError.Network)
        val n = vm.await { it.recordingNotice != null }.recordingNotice!!
        assertTrue(n.onDeviceAvailable && n.sarvamAvailable)
        assertEquals(1, t.voice.requests.size) // nothing was re-sent or uploaded automatically
        vm.startVoice(com.daraza.app.ai.speech.RecognitionPreference.SARVAM)
        vm.await { it.phase == Phase.LISTENING }
        assertEquals(com.daraza.app.ai.speech.RecognitionPreference.SARVAM, t.voice.requests.last().preference)
    }

    @Test fun leavingTheScreenWhileListeningReleasesTheMicrophone() {
        val vm = vm(); vm.listen()
        vm.onScreenStopped()
        assertEquals(Phase.IDLE, vm.await { it.phase == Phase.IDLE }.phase); assertEquals(1, t.voice.cancelCount)
    }

    @Test fun cancellingDiscardsEverything() {
        val vm = vm(); vm.listen(); t.voice.hear("half a sentence")
        vm.cancelVoice()
        val s = vm.await { it.phase == Phase.IDLE && it.voiceInfo != null }
        assertEquals(com.daraza.app.feature.assistant.VoiceInfo.CANCELLED, s.voiceInfo); assertEquals("", s.input); assertTrue(t.gemini.requests.isEmpty())
    }

    @Test fun theMicrophoneIsNeverClaimedWhileOnlyStarting() {
        t.voice.stayInitializing = true
        val vm = vm(); vm.startVoice()
        assertEquals(Phase.INITIALIZING, vm.await { it.phase == Phase.INITIALIZING }.phase)
        t.voice.listening()
        assertEquals(Phase.LISTENING, vm.await { it.phase == Phase.LISTENING }.phase)
    }

    @Test fun permissionAndKeyProblemsAreSurfacedAsEvents() {
        val vm = vm()
        val events = java.util.Collections.synchronizedList(mutableListOf<AssistantEvent>())
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch2 { vm.eventFlow.collect { events += it } }
        t.voice.permitted = false
        vm.startVoice(); Thread.sleep(150)
        t.voice.permitted = true; t.voice.startResult = com.daraza.app.ai.speech.StartResult.Unavailable(com.daraza.app.ai.speech.SpeechError.SarvamNotConfigured)
        vm.startVoice(); Thread.sleep(150)
        job.cancel()
        assertEquals(listOf(AssistantEvent.NeedsMicPermission, AssistantEvent.NeedsSarvamKey), events.toList())
        t.voice.startResult = com.daraza.app.ai.speech.StartResult.Unavailable(com.daraza.app.ai.speech.SpeechError.ServiceUnavailable) // a phone with no recognition service
        vm.startVoice()
        val s = vm.await { it.recordingNotice != null }
        assertEquals(com.daraza.app.ai.speech.SpeechError.ServiceUnavailable, s.recordingNotice!!.error); assertEquals(Phase.IDLE, s.phase)
    }

    @Test fun typedMessagesAreUnaffectedByVoiceBeingBusy() {
        val vm = vm(); vm.listen()
        vm.onInputChange("typed while listening")
        assertFalse(vm.await { it.input.isNotEmpty() }.canSend) // sending waits until listening ends, so two things never run at once
        vm.cancelVoice(); vm.await { it.phase == Phase.IDLE }
        assertTrue(vm.await { it.canSend }.canSend)
    }

    // ---------------------------------------------------------------- speaking

    @Test fun spokenAnswersUseSarvamAndOtherwiseSaySoHonestly() {
        run { t.services.settings.setVoice { it.copy(spokenResponses = true) } }
        loan(10_000, "2027-11-01", rate = "2")
        t.gemini.reply("""{"intent":"GET_TOTAL_LENT"}"""); t.gemini.reply("fail the reword") // unfaithful wording -> local sentence is spoken
        val vm = vm()
        vm.await { it.spokenResponses }
        vm.onPromptSelected("how much have I lent")
        vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }
        assertTrue(waitFor { t.tts.spoken.isNotEmpty() })
        assertEquals("en-IN", t.tts.spoken.single().second); assertEquals(1, t.player.played)

        // Sarvam down and no phone voice: text only, with a note
        t.tts.result = AiResult.Failure(AiError.Network)
        val id = vm.state.value.messages.last { it.kind == MessageKind.ANSWER }.id
        vm.toggleSpeak(id, "Hello there")
        val s = vm.await { it.speechNote != null }
        assertEquals(SpeechNote.PROVIDER_FAILED, s.speechNote); assertNull(s.speakingMessageId)
    }

    @Test fun assameseIsNeverSentToSarvamSpeech() {
        run { t.services.settings.setVoice { it.copy(replyLanguage = "as-IN") } }
        val vm = vm()
        vm.await { it.messages.isEmpty() }
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"নমস্কাৰ, মই আপোনাক কেনেকৈ সহায় কৰিব পাৰোঁ?"}""")
        vm.onPromptSelected("নমস্কাৰ")
        val a = vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }.messages.last()
        vm.toggleSpeak(a.id, a.text)
        val s = vm.await { it.speechNote != null }
        assertEquals(SpeechNote.NO_VOICE, s.speechNote); assertTrue(t.tts.spoken.isEmpty())
        t.device.languages = setOf("as-IN")
        vm.dismissSpeechNote(); vm.toggleSpeak(a.id, a.text)
        assertTrue(waitFor { t.device.spoken.isNotEmpty() })
        assertEquals("as-IN", t.device.spoken.single().second); assertTrue(t.tts.spoken.isEmpty())
    }

    // ---------------------------------------------------------------- edit vs create disambiguation

    @Test fun matchingCreateLoanAsksToEditExistingOrCreateNew() {
        val b = run { repos.borrowers.createBorrower(NewBorrower("Rahul")).getOrThrow() }
        val lendingDate = today.minusDays(2).toString()
        val existing = loan(30_000, lendingDate, rate = "4", borrowerId = b.id)

        // Gemini interprets follow-up "इंटरेस्ट को 5% कर दो" as CREATE_LOAN with the same principal and date
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":30000,"interest_rate":5,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED","date":"$lendingDate"}}""")
        val vm = vm()
        vm.onPromptSelected("इंटरेस्ट को 5% कर दो")

        val choiceState = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }
        val choiceMsg = choiceState.messages.single { m -> m.kind == MessageKind.CHOICES }
        assertEquals(listOf("मौजूदा कर्ज़ बदलें", "नया कर्ज़ बनाएँ"), choiceMsg.choices)
        assertEquals(1, count("loans"))

        // User chooses "मौजूदा कर्ज़ बदलें" -> proposes EditLoanAction in Hindi
        vm.onChoice(choiceMsg.id, 0)
        val propState = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }
        val propMsg = propState.messages.single { m -> m.kind == MessageKind.PROPOSAL }
        assertEquals("यह कर्ज़ बदलें?", propMsg.action!!.card.title)
        assertEquals(1, count("loans"))

        // Edit the proposal rate from 5% to 6% before confirming
        vm.onEdit(propMsg.id) { it.copy(rate = "6") }
        val editedState = vm.await { it.messages.count { m -> m.kind == MessageKind.PROPOSAL } == 2 }
        val editedProp = editedState.messages.filter { m -> m.kind == MessageKind.PROPOSAL }.last()
        assertEquals("4% प्रति माह → 6% प्रति माह", editedProp.action!!.card.rows.first { it.label == "ब्याज" }.value)

        // Confirming updates the existing loan's rate without creating a second loan
        vm.onConfirm(editedProp.id)
        val doneState = vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(1, count("loans"))
        val resultMsg = doneState.messages.single { m -> m.kind == MessageKind.RESULT }
        assertEquals(existing.id, resultMsg.loanId)
        assertTrue(resultMsg.text.contains("कर्ज़ अपडेट हुआ"))
        val configs = run { repos.loans.getInterestConfigurations(existing.id).getOrThrow() }
        assertEquals("6", configs.maxBy { it.effectiveDate }.rate.stripTrailingZeros().toPlainString())
    }

    @Test fun choosingCreateNewLoanCreatesSecondLoan() {
        val b = run { repos.borrowers.createBorrower(NewBorrower("Rahul")).getOrThrow() }
        val lendingDate = today.minusDays(2).toString()
        loan(30_000, lendingDate, rate = "4", borrowerId = b.id)

        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":30000,"interest_rate":5,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED","date":"$lendingDate"}}""")
        val vm = vm()
        vm.onPromptSelected("इंटरेस्ट को 5% कर दो")

        val choiceMsg = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }.messages.single { m -> m.kind == MessageKind.CHOICES }
        vm.onChoice(choiceMsg.id, 1) // Create a new loan
        val propMsg = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { m -> m.kind == MessageKind.PROPOSAL }
        assertEquals("यह कर्ज़ बनाएँ?", propMsg.action!!.card.title)

        vm.onConfirm(propMsg.id)
        vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }
        assertEquals(2, count("loans"))
    }

    @Test fun loanTypeQuestionWhilePendingNeverEchoesAndLentWithFirstJune2027SupersedesProposal() {
        val vm = vm()
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Sakshi","principal":20000,"interest_rate":3,"interest_period":"MONTHLY"}}""")
        vm.onPromptSelected("I lent Sakshi 20000 rupees on 3% interest per month")
        val askType = vm.await { it.messages.any { m -> m.kind == MessageKind.CHOICES } }.messages.single { it.kind == MessageKind.CHOICES }
        assertTrue(askType.text.contains("open-ended or a fixed-term loan"))
        vm.onChoice(askType.id, 0)
        val firstProp = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        assertEquals(Phase.WAITING_CONFIRMATION, vm.state.value.phase)

        t.gemini.reply("""{"intent":"CLARIFICATION_REQUIRED","clarification_question":"Is this loan open-ended or a fixed loan?"}""")
        vm.onPromptSelected("is this loan open ended or a fixed loan")
        val pendingChoices = vm.await { s -> s.messages.count { it.kind == MessageKind.CHOICES } == 2 }.messages.last { it.kind == MessageKind.CHOICES }
        assertTrue(pendingChoices.text.contains("currently Open-ended"))
        assertTrue(pendingChoices.choices.any { it.contains("Fixed-term — 6 months") })

        t.gemini.reply("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Sakshi","date":"2028-06-01"}}""")
        vm.onPromptSelected("i lent Sakshi 20000 rupees 3% interest and she will return it to me in first June 2028")
        val updateOrNew = vm.await { s -> s.messages.count { it.kind == MessageKind.CHOICES } == 3 }.messages.last { it.kind == MessageKind.CHOICES }
        assertTrue(updateOrNew.text.contains("unconfirmed loan proposal"))
        vm.onChoice(updateOrNew.id, 0)
        val updatedProp = vm.await { s -> s.messages.count { it.kind == MessageKind.PROPOSAL } == 2 }.messages.last { it.kind == MessageKind.PROPOSAL }
        assertEquals(ActionStatus.SUPERSEDED.name, vm.state.value.messages.first { it.id == firstProp.id }.status)
        val rows = updatedProp.action!!.card.rows.associate { it.label to it.value }
        assertEquals("Fixed-term", rows["Loan type"])
        assertEquals("1 Jun 2028", rows["Repayment due"])
        assertEquals(0, count("loans"))
    }

    @Test fun futurePortfolioQueriesIncludeBothLoansAndProjectToTargetDate() {
        val rahul = run { repos.borrowers.createBorrower(NewBorrower("Rahul")).getOrThrow() }
        val amit = run { repos.borrowers.createBorrower(NewBorrower("Amit")).getOrThrow() }
        // Fixed loan of 30k at 4%/mo till 4 months after today, open-ended loan of 5k at 6%/mo from 18 days ago
        val l1 = loan(
            30_000,
            today.minusDays(2).toString(),
            rate = "4",
            borrowerId = rahul.id,
            type = com.daraza.app.domain.model.LoanType.FIXED_TERM,
            maturity = today.plusMonths(4).toString(),
        )
        val l2 = loan(5_000, today.minusDays(18).toString(), rate = "6", borrowerId = amit.id)
        val targetDate = today.plusMonths(6).withDayOfMonth(today.plusMonths(6).lengthOfMonth())
        val targetMonth = "%04d-%02d".format(targetDate.year, targetDate.monthValue)

        // Gemini wrongly carries Rahul from history and asks for total by future month
        t.gemini.reply("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul","month":"$targetMonth"}}""")
        t.gemini.reply("₹77,777")
        val vm = vm()
        vm.onPromptSelected("how much money I'll get in total by ${targetDate.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${targetDate.year}")

        val s = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }
        val ans = s.messages.last { it.kind == MessageKind.ANSWER }
        val expected = balance(l1.id, targetDate.toString()).totalOutstanding + balance(l2.id, targetDate.toString()).totalOutstanding
        assertTrue(ans.text.contains(CurrencyFormatter.formatInr(expected.paise)))
        assertTrue(ans.lines.any { it.value == CurrencyFormatter.formatInr(expected.paise) })
        assertTrue(ans.lines.any { it.label.startsWith("Rahul") } && ans.lines.any { it.label.startsWith("Amit") })

        // Interest projection query across both loans
        t.gemini.reply("""{"intent":"GET_INTEREST_SUMMARY","entities":{"borrower_name":"Rahul","month":"$targetMonth"}}""")
        t.gemini.reply("₹77,777")
        vm.onPromptSelected("till ${targetDate.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${targetDate.year} how much will i earn")
        val s2 = vm.await { it.messages.count { m -> m.kind == MessageKind.ANSWER } == 2 }
        val ans2 = s2.messages.last { it.kind == MessageKind.ANSWER }
        val expectedInt = balance(l1.id, targetDate.toString()).totalInterest + balance(l2.id, targetDate.toString()).totalInterest
        assertTrue("Expected ${CurrencyFormatter.formatInr(expectedInt.paise)} in ${ans2.text}", ans2.text.contains(CurrencyFormatter.formatInr(expectedInt.paise)))
        assertTrue(ans2.lines.any { it.value == CurrencyFormatter.formatInr(expectedInt.paise) })
    }

    @Test fun stoppingSpeechQuicklyDoesNotShowNoVoiceError() {
        run { t.services.deleteKey(ProviderId.SARVAM) }
        t.tts.result = AiResult.Failure(AiError.Network) // TestAiFactory configures sarvamConfigured={true}; ensure playback reaches device speaker
        t.device.languages = setOf("en-IN")
        t.device.holdPlayback = true
        val vm = vm()
        vm.await { it.messages.isEmpty() }
        t.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"Hello, this is a longer spoken reply."}""")
        vm.onPromptSelected("hello")
        val msg = vm.await { it.messages.any { m -> m.kind == MessageKind.ASSISTANT } }.messages.last()

        vm.toggleSpeak(msg.id, msg.text)
        val speaking = vm.await { it.speakingMessageId == msg.id }
        assertEquals(Phase.SPEAKING, speaking.phase)

        vm.toggleSpeak(msg.id, msg.text)
        val stopped = vm.await { it.speakingMessageId == null && it.phase == Phase.IDLE }
        assertNull(stopped.speechNote)
    }

    @Test fun devanagariAndSpeakHindiAutoRespondInPureHindiAndReturnToEnglish() {
        val vm = vm()
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":2000,"interest_rate":4,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2028-03-10"}}""")
        vm.onPromptSelected("मैंने रिया को ₹2000 दिए चार परसेंट प्रति माह ब्याज पर नियत अवधि 10 मार्च 2028 तक")
        val prop = vm.await { it.messages.any { m -> m.kind == MessageKind.PROPOSAL } }.messages.single { it.kind == MessageKind.PROPOSAL }
        assertEquals("यह कर्ज़ बनाएँ?", prop.action!!.card.title)
        assertTrue(prop.action.card.rows.any { it.label == "कर्ज़ का प्रकार" && it.value == "नियत अवधि" })
        vm.onConfirm(prop.id)
        val res = vm.await { it.messages.any { m -> m.kind == MessageKind.RESULT } }.messages.single { it.kind == MessageKind.RESULT }
        assertTrue(res.text.contains("कर्ज़ बन गया।"))

        // Switching back to an English query returns English unless Speak: हिन्दी or Reply language Hindi is enabled.
        t.gemini.reply("""{"intent":"GET_TOTAL_LENT","entities":{}}""")
        t.gemini.reply("You have lent ₹2,000.00 in total.")
        vm.onPromptSelected("How much have I lent in total?")
        val enAns = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }.messages.last { it.kind == MessageKind.ANSWER }
        assertTrue(enAns.lines.any { it.label == "Open loans" })

        // Toggling Speak: हिन्दी switches subsequent English/Latin turns to pure Hindi.
        vm.selectSpeechScript("hi-IN")
        val hiToggleState = vm.await { it.respondInHindi }
        assertTrue(hiToggleState.respondInHindi)
        t.gemini.reply("""{"intent":"GET_TOTAL_LENT","entities":{}}""")
        t.gemini.reply("आपने कुल ₹2,000.00 उधार दिए हैं।")
        vm.onPromptSelected("How much have I lent in total?")
        val hiAns = vm.await { it.messages.count { m -> m.kind == MessageKind.ANSWER } == 2 }.messages.last { it.kind == MessageKind.ANSWER }
        assertTrue(hiAns.lines.any { it.label == "सक्रिय कर्ज़" })

        // Swapping Speak: EN respects EN mode even when sending Devanagari text (e.g. via Copy previous).
        vm.selectSpeechScript("en-IN")
        val enToggleState = vm.await { !it.respondInHindi && it.explicitSpeechScriptTag == "en-IN" }
        assertEquals("en-IN", enToggleState.explicitSpeechScriptTag)
        t.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":3000,"interest_rate":3,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2028-06-10"}}""")
        vm.onPromptSelected("मैं रिया को ₹3000 उधार दिए 3% ब्याज पर हर महीने और वह मुझे लौटा देगी 10 जून 2028 को")
        val enProp = vm.await { it.messages.count { m -> m.kind == MessageKind.PROPOSAL } == 2 }.messages.last { it.kind == MessageKind.PROPOSAL }
        assertEquals("Create this loan?", enProp.action!!.card.title)
        assertEquals(false, enProp.hindi)
        assertTrue(enProp.action.card.rows.any { it.label == "Loan type" && it.value == "Fixed-term" })
        vm.onConfirm(enProp.id)
        val enRes = vm.await { it.messages.count { m -> m.kind == MessageKind.RESULT } == 2 }.messages.last { it.kind == MessageKind.RESULT }
        assertTrue(enRes.text.contains("Loan created."))
        assertEquals(false, enRes.hindi)
    }

    @Test fun replyLanguageHindiRespondsInPureHindiEvenWithEnglishUi() {
        run { t.services.settings.setVoice { it.copy(replyLanguage = "hi-IN") } }
        val vm = vm()
        val s = vm.await { it.respondInHindi }
        assertTrue(s.respondInHindi)
        t.gemini.reply("""{"intent":"GET_TOTAL_LENT","entities":{}}""")
        t.gemini.reply("आपने अभी तक कोई कर्ज़ दर्ज नहीं किया है।")
        vm.onPromptSelected("How many active loans do I have?")
        val ans = vm.await { it.messages.any { m -> m.kind == MessageKind.ANSWER } }.messages.last { it.kind == MessageKind.ANSWER }
        assertTrue(ans.lines.any { it.label == "सक्रिय कर्ज़" })
    }

    private fun kotlinx.coroutines.CoroutineScope.launch2(block: suspend () -> Unit) = this.launch { block() }

    /** Polls a condition for up to [ms]; returns whether it became true. */
    private fun waitFor(ms: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
        return cond()
    }
}
