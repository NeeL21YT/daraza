package com.daraza.app.ai

import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.daraza.app.DarazaApplication
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.local.DeviceAiCapability
import com.daraza.app.ai.local.LocalConversationProvider
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.local.LocalModelProfile
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.data.ScriptedIds
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OPT-IN on-device Local AI smoke test covering newer Hindi/English lending, date, pure-Hindi UI,
 * and two-date hypothetical repayment phrases across real downloaded GGUF models on emulator/device.
 *
 * Run via:
 *   adb shell am instrument -w -e class com.daraza.app.ai.LocalModelSmokeTest \
 *     -e smoke true [-e models gemma-3-270m-it,qwen3-0.6b,qwen3-1.7b] \
 *     com.daraza.app.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class LocalModelSmokeTest {
    private data class SmokeCase(
        val name: String,
        val phrase: String,
        val forceHindi: Boolean,
        val priorMessages: List<AiChatMessage> = emptyList(),
        val pendingProposal: ProposedAction? = null,
        val verify: suspend (AssistantEngine, EngineResult) -> String?,
    )

    @Test fun smokeTestRealLocalModelsWithNewPhrases() {
        val args = InstrumentationRegistry.getArguments()
        val runSmoke = args.getString("smoke")?.equals("true", ignoreCase = true) == true ||
            !args.getString("models").isNullOrBlank()
        assumeTrue("pass -e smoke true or -e models <ids> to run LocalModelSmokeTest", runSmoke)
        runSmokeSuite("new_phrases", smokeCases())
    }

    @Test fun smokeTestAggressiveBrokenVillageEnglish() {
        val args = InstrumentationRegistry.getArguments()
        val runBroken = args.getString("broken")?.equals("true", ignoreCase = true) == true ||
            args.getString("smoke")?.equals("true", ignoreCase = true) == true
        assumeTrue("pass -e broken true or -e smoke true to run broken village English smoke test", runBroken)
        runSmokeSuite("broken_village_en", brokenVillageEnglishCases())
    }

    @Test fun smokeTestMoreNewRealWorldCases() {
        val args = InstrumentationRegistry.getArguments()
        val runMore = args.getString("more")?.equals("true", ignoreCase = true) == true ||
            args.getString("smoke")?.equals("true", ignoreCase = true) == true
        assumeTrue("pass -e more true or -e smoke true to run extended real-world NLU smoke test", runMore)
        runSmokeSuite("more_new_cases", moreNewCases(), extraSeed = ::seedMoreNewLedger)
    }

    @Test fun smokeTestNegatedNonPaymentHypotheticals() {
        val args = InstrumentationRegistry.getArguments()
        val runNegated = args.getString("negated")?.equals("true", ignoreCase = true) == true ||
            args.getString("smoke")?.equals("true", ignoreCase = true) == true
        assumeTrue("pass -e negated true or -e smoke true to run negated non-payment smoke test", runNegated)
        runSmokeSuite("negated_no_pay", negatedNoPayCases(), extraSeed = ::seedNegatedNoPayLedger)
    }

    @Test fun smokeTestHinglishPromptAudit() {
        val args = InstrumentationRegistry.getArguments()
        val runAudit = args.getString("audit")?.equals("true", ignoreCase = true) == true ||
            args.getString("smoke")?.equals("true", ignoreCase = true) == true
        assumeTrue("pass -e audit true or -e smoke true to run Hinglish audit smoke test", runAudit)
        runSmokeSuite("hinglish_audit", hinglishAuditCases(), extraSeed = ::seedHinglishAuditLedger)
    }

    private suspend fun seedHinglishAuditLedger(repos: RoomLendingRepositories, clock: Clock) {
        val priya = repos.borrowers.createBorrower(NewBorrower("Priya")).getOrThrow()
        val cfg = repos.interest.createConfiguration(
            InterestConfiguration(
                id = "",
                calculationType = InterestCalculationType.SIMPLE,
                rate = BigDecimal("2"),
                ratePeriod = InterestRatePeriod.MONTHLY,
                compoundingFrequency = CompoundingFrequency.NONE,
                effectiveDate = LocalDate.of(2026, 11, 1),
                createdAt = clock.instant(),
            ),
        ).getOrThrow()
        repos.loans.createLoan(
            NewLoan(
                borrowerId = priya.id,
                principal = Money(500_000L),
                lendingDate = LocalDate.of(2026, 11, 1),
                loanType = LoanType.OPEN_ENDED,
                maturityDate = null,
                interestConfigurationId = cfg.id,
            ),
        ).getOrThrow()
    }

    private fun hinglishAuditCases(): List<SmokeCase> = listOf(
        SmokeCase(
            name = "audit_1_4_har_mahine_before_rate",
            phrase = "Suresh ko 10000 rupaye diye, har mahine 1.5% compound interest lagega.",
            forceHindi = false,
        ) { engine, res ->
            val askComp = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected compounding frequency Clarification, got: ${brief(res)}"
            if (!askComp.question.contains("added to the balance", ignoreCase = true)) {
                return@SmokeCase "expected compounding question (not period prompt), got: ${askComp.question}"
            }
            val askType = engine.resolve(askComp.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Clarification
                ?: return@SmokeCase "expected loan-type Clarification"
            val prop = (engine.resolve(askType.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.principalPaise != 1_000_000L || prop.rate != "1.5" || prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.calculationType != InterestCalculationType.COMPOUND) {
                return@SmokeCase "expected 10000 1.5% MONTHLY COMPOUND, got $prop"
            }
            null
        },
        SmokeCase(
            name = "audit_2_3_full_payoff_shortcut",
            phrase = "Priya ne poora paisa lauta diya.",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected settlement Clarification, got: ${brief(res)}"
            if (clarify.choices.none { it.label.contains("Settle full balance") }) {
                return@SmokeCase "expected Settle full balance choice, got: ${clarify.question} / ${clarify.choices.map { it.label }}"
            }
            null
        },
        SmokeCase(
            name = "audit_3_4_agle_3_mahine_no_pay_projection",
            phrase = "Agar Rahul agle 3 mahine payment nahi karta toh kitna dena padega?",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected projected Answer, got: ${brief(res)}"
            if (!ans.text.contains("21 Mar 2027") || !ans.text.contains("assuming no repayments", ignoreCase = true)) {
                return@SmokeCase "expected 21 Mar 2027 unpaid projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "audit_4_3_rate_comparison_no_auto_edit",
            phrase = "Agar main Priya ko 2% ki jagah 1% interest kar doon toh kya difference hoga?",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected what-if comparison Clarification (not EditLoanAction), got: ${brief(res)}"
            if (!clarify.question.contains("what-if comparison", ignoreCase = true)) {
                return@SmokeCase "expected what-if comparison explanation, got: ${clarify.question}"
            }
            null
        },
        SmokeCase(
            name = "audit_5_3_speaker_borrowed_rejected",
            phrase = "Maine Rahul se paise liye",
            forceHindi = false,
        ) { _, res ->
            val rej = res as? EngineResult.Rejected
                ?: return@SmokeCase "expected Rejected for speaker-borrowed loan, got: ${brief(res)}"
            if (!rej.text.contains("borrowed", ignoreCase = true)) {
                return@SmokeCase "expected borrowed explanation, got: ${rej.text}"
            }
            null
        },
        SmokeCase(
            name = "audit_5_6_dene_hain_obligation_query",
            phrase = "Rahul ne 1000 dene hain",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected outstanding balance Answer (not repayment), got: ${brief(res)}"
            if (!ans.text.contains("Rahul")) {
                return@SmokeCase "expected Rahul balance Answer, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "audit_6_4_close_loan_settlement_prompt",
            phrase = "Rahul ka loan close kar do.",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected settlement Clarification for close loan, got: ${brief(res)}"
            if (!clarify.question.contains("settling", ignoreCase = true) || clarify.choices.none { it.label.contains("Settle full balance") }) {
                return@SmokeCase "expected full-balance settlement prompt, got: ${clarify.question} / ${clarify.choices.map { it.label }}"
            }
            null
        },
        SmokeCase(
            name = "audit_7_3_repay_kiye_adjust_karo_stays_repayment",
            phrase = "Priya ne 3000 repay kiye, pehle interest aur phir principal mein adjust karo.",
            forceHindi = false,
        ) { engine, res ->
            val prop = when (res) {
                is EngineResult.Proposal -> res.action as? RecordRepaymentAction
                is EngineResult.Clarification -> (engine.resolve(res.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Proposal)?.action as? RecordRepaymentAction
                else -> null
            } ?: return@SmokeCase "expected RecordRepaymentAction (never EditLoanAction), got: ${brief(res)}"
            if (prop.amountPaise != 300_000L) return@SmokeCase "expected ₹3,000 repayment, got $prop"
            null
        },
        SmokeCase(
            name = "audit_7_5_rate_change_2_se_1_5",
            phrase = "Rahul ka interest rate 2% se 1.5% kar do, aaj se.",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? EditLoanAction
                ?: return@SmokeCase "expected EditLoanAction Proposal, got: ${brief(res)}"
            if (prop.newRate != "1.5") return@SmokeCase "expected newRate=1.5, got: ${prop.newRate}"
            null
        },
        SmokeCase(
            name = "audit_7_6_same_day_do_baar_500",
            phrase = "Ek hi din mein Rahul ne do baar 500 rupaye diye.",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected duplicate-payment Clarification, got: ${brief(res)}"
            val labels = clarify.choices.joinToString { it.label }
            if (!labels.contains("₹500.00") || !labels.contains("₹1,000.00")) {
                return@SmokeCase "expected ₹500.00 and ₹1,000.00 choices, got: $labels"
            }
            null
        },
        SmokeCase(
            name = "audit_demo5_abhi_immediate_whatif",
            phrase = "Rahul agar abhi 5,000 de de toh kitna baki rahega?",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected immediate Answer for Hinglish 'abhi', got: ${brief(res)}"
            if (!ans.text.contains("21 Dec 2026") || !ans.text.contains("5,000.00")) {
                return@SmokeCase "expected what-if preview on 21 Dec 2026 for ₹5,000.00, got: ${ans.text}"
            }
            null
        },
    )

    private suspend fun seedNegatedNoPayLedger(repos: RoomLendingRepositories, clock: Clock) {
        val borrower = repos.borrowers.createBorrower(NewBorrower("Rekha")).getOrThrow()
        val cfg = repos.interest.createConfiguration(
            InterestConfiguration(
                id = "",
                calculationType = InterestCalculationType.SIMPLE,
                rate = BigDecimal("2"),
                ratePeriod = InterestRatePeriod.MONTHLY,
                compoundingFrequency = CompoundingFrequency.NONE,
                effectiveDate = LocalDate.of(2026, 12, 21),
                createdAt = clock.instant(),
            ),
        ).getOrThrow()
        repos.loans.createLoan(
            NewLoan(
                borrowerId = borrower.id,
                principal = Money(3_000_000L),
                lendingDate = LocalDate.of(2026, 12, 21),
                loanType = LoanType.FIXED_TERM,
                maturityDate = LocalDate.of(2027, 3, 21),
                interestConfigurationId = cfg.id,
            ),
        ).getOrThrow()
    }

    private fun negatedNoPayCases(): List<SmokeCase> = listOf(
        SmokeCase(
            name = "exact_screenshot_rekha_doesnt_pays_aug_2027",
            phrase = "if Rekha doesn't pays me till August 2027 how much she has to pay me",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected projected Answer, got: ${brief(res)}"
            if (!ans.text.contains("31 Aug 2027") || !ans.text.contains("assuming no repayments", ignoreCase = true) || !ans.text.contains("31,800.00")) {
                return@SmokeCase "expected 31 Aug 2027 unpaid projection with 31,800.00 due-date total, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "rekha_doesnt_pay_interest_aug_2027",
            phrase = "if Rekha does not pay me till August 2027 how much interest will I earn",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected projected interest Answer, got: ${brief(res)}"
            if (!ans.text.contains("31 Aug 2027") || !ans.text.contains("interest", ignoreCase = true)) {
                return@SmokeCase "expected 31 Aug 2027 interest projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "hindi_rekha_nahi_deti_aug_2027_after_whatif",
            phrase = "अगर Rekha अगस्त 2027 तक पैसे नहीं देती तो उसे कितना देना होगा",
            forceHindi = true,
            priorMessages = listOf(
                AiChatMessage(ChatRole.MODEL, "How much would Rekha pay back? Type any amount"),
            ),
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected Hindi projected Answer, got: ${brief(res)}"
            if (!ans.text.contains("2027") || !ans.text.contains("31,800.00")) {
                return@SmokeCase "expected Aug 2027 Hindi projection with 31,800.00 due-date total, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "hindi_koi_bhugtan_na_ho_interest_aug_2027",
            phrase = "अगर कोई भुगतान न हो तो अगस्त 2027 तक कितना ब्याज बनेगा",
            forceHindi = true,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected Hindi interest projection Answer, got: ${brief(res)}"
            if (!ans.text.contains("2027") || !ans.text.contains("ब्याज")) {
                return@SmokeCase "expected Aug 2027 Hindi interest projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "negated_contrast_positive_still_simulates",
            phrase = "if Rekha doesn't pay in Jan but pays 2000 in Feb",
            forceHindi = false,
        ) { _, res ->
            val text = when (res) {
                is EngineResult.Clarification -> res.question
                is EngineResult.Answer -> res.text
                else -> return@SmokeCase "expected repayment simulation for ₹2,000.00 on 28 Feb 2027, got: ${brief(res)}"
            }
            if (!text.contains("2,000.00") || !text.contains("28 Feb 2027")) {
                return@SmokeCase "expected ₹2,000.00 simulation on 28 Feb 2027 (not Jan), got: $text"
            }
            null
        },
    )

    private fun runSmokeSuite(
        suiteName: String,
        cases: List<SmokeCase>,
        extraSeed: (suspend (RoomLendingRepositories, Clock) -> Unit)? = null,
    ) {
        val args = InstrumentationRegistry.getArguments()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val appEngine = (ctx.applicationContext as? DarazaApplication)?.container?.localInferenceEngine
        runBlocking { appEngine?.unload() }

        val manager = LocalModelManager(ctx)
        val wantedIds = args.getString("models")
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: LocalModelProfile.entries.filter { manager.installedFile(it) != null }.map { it.id }
        assumeTrue("No local GGUF models installed on device", wantedIds.isNotEmpty())

        val engine = LocalInferenceEngine(ctx, capabilityOverride = { DeviceAiCapability(8192, false, true, 4) })
        val localProvider = LocalConversationProvider(engine)
        val today = LocalDate.of(2026, 12, 21)
        val clock = Clock.fixed(Instant.parse("2026-12-21T06:30:00Z"), ZoneId.of("Asia/Kolkata"))

        val failures = mutableListOf<String>()
        val summary = StringBuilder()

        try {
            for (modelId in wantedIds) {
                val profile = LocalModelProfile.entries.first { it.id == modelId }
                val file = manager.installedFile(profile) ?: error("Model $modelId not installed")
                runBlocking {
                    engine.load(profile, file).getOrThrow()
                }

                val ids = ScriptedIds()
                val db = DarazaDatabase.configure(
                    Room.inMemoryDatabaseBuilder(ctx, DarazaDatabase::class.java),
                ).allowMainThreadQueries().build()
                try {
                    val repos = RoomLendingRepositories(db, clock, ids)
                    runBlocking {
                        val rahul = repos.borrowers.createBorrower(NewBorrower("Rahul")).getOrThrow()
                        val rahulCfg = repos.interest.createConfiguration(
                            InterestConfiguration(
                                id = "",
                                calculationType = InterestCalculationType.SIMPLE,
                                rate = BigDecimal("4"),
                                ratePeriod = InterestRatePeriod.MONTHLY,
                                compoundingFrequency = CompoundingFrequency.NONE,
                                effectiveDate = LocalDate.of(2026, 12, 17),
                                createdAt = clock.instant(),
                            ),
                        ).getOrThrow()
                        repos.loans.createLoan(
                            NewLoan(
                                borrowerId = rahul.id,
                                principal = Money(3_000_000L),
                                lendingDate = LocalDate.of(2026, 12, 17),
                                loanType = LoanType.FIXED_TERM,
                                maturityDate = LocalDate.of(2027, 4, 1),
                                interestConfigurationId = rahulCfg.id,
                            ),
                        ).getOrThrow()

                        val laxmi = repos.borrowers.createBorrower(NewBorrower("Laxmi")).getOrThrow()
                        val laxmiCfg = repos.interest.createConfiguration(
                            InterestConfiguration(
                                id = "",
                                calculationType = InterestCalculationType.SIMPLE,
                                rate = BigDecimal("2"),
                                ratePeriod = InterestRatePeriod.MONTHLY,
                                compoundingFrequency = CompoundingFrequency.NONE,
                                effectiveDate = LocalDate.of(2026, 11, 21),
                                createdAt = clock.instant(),
                            ),
                        ).getOrThrow()
                        repos.loans.createLoan(
                            NewLoan(
                                borrowerId = laxmi.id,
                                principal = Money(500_000L),
                                lendingDate = LocalDate.of(2026, 11, 21),
                                loanType = LoanType.OPEN_ENDED,
                                maturityDate = null,
                                interestConfigurationId = laxmiCfg.id,
                            ),
                        ).getOrThrow()

                        extraSeed?.invoke(repos, clock)
                    }

                    val testAi = TestAiFactory.build(
                        context = ctx,
                        db = db,
                        lending = repos,
                        clock = clock,
                        today = today,
                        localInferenceEngine = engine,
                        localProvider = localProvider,
                    )
                    runBlocking {
                        testAi.services.settings.setChatProvider(ChatProvider.LOCAL)
                    }
                    val aiEngine = testAi.services.engine

                    var passed = 0
                    for (c in cases) {
                        val started = System.nanoTime()
                        val res = runBlocking {
                            aiEngine.handle(
                                c.priorMessages + AiChatMessage(ChatRole.USER, c.phrase),
                                pendingProposal = c.pendingProposal,
                                forceHindi = c.forceHindi,
                            )
                        }
                        val elapsedMs = (System.nanoTime() - started) / 1_000_000
                        val err = runBlocking { c.verify(aiEngine, res) }
                        if (err == null) {
                            passed++
                            Log.i(TAG, "[$suiteName:${profile.id}] PASS ${elapsedMs}ms ${c.name} -> ${brief(res)}")
                        } else {
                            val msg = "[$suiteName:${profile.id}] FAIL ${elapsedMs}ms ${c.name}: $err | got=${brief(res)}"
                            Log.e(TAG, msg)
                            failures += msg
                        }
                    }
                    summary.appendLine("${profile.id}: $passed/${cases.size}")
                    Log.w(TAG, "MODEL SUMMARY [$suiteName] ${profile.id}: $passed/${cases.size}")
                } finally {
                    db.close()
                    runBlocking { engine.unload() }
                }
            }
        } finally {
            engine.close()
        }

        assertTrue("Local model [$suiteName] smoke failures:\n${failures.joinToString("\n")}\nSummary:\n$summary", failures.isEmpty())
    }

    private fun smokeCases(): List<SmokeCase> = listOf(
        SmokeCase(
            name = "en_grant_compound_for_month_at_date",
            phrase = "I granted loan to Riya at rupees 5000 at 3% interest for month it's a compound interest and she will return it to me at 17th June 2027",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking compounding frequency"
            if (!clarify.question.contains("added to the balance", ignoreCase = true)) {
                return@SmokeCase "unexpected clarification question: ${clarify.question}"
            }
            val prop = (engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Proposal)
                ?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction after picking compounding choice"
            if (prop.borrowerName != "Riya" || prop.principalPaise != 500_000L || prop.rate != "3" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.calculationType != InterestCalculationType.COMPOUND ||
                prop.loanType != LoanType.FIXED_TERM || prop.maturityDate != "2027-06-17"
            ) {
                return@SmokeCase "mismatched loan action: $prop"
            }
            null
        },
        SmokeCase(
            name = "en_extend_rupees_open_ended",
            phrase = "I extended a loan to Kavya at rupees 4000 2% monthly open ended",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Kavya" || prop.principalPaise != 400_000L || prop.rate != "2" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "mismatched loan action: $prop"
            }
            null
        },
        SmokeCase(
            name = "hi_phonetic_char_parsent_pure_hindi_card",
            phrase = "मैं रिया को ₹2000 उधार दिए चार परसेंट ब्याज के और वह मुझे 10 दिसंबर 2027 को लौटा देगी",
            forceHindi = true,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking rate period in Hindi"
            if (!clarify.question.contains("4%") || clarify.question.contains("18%")) {
                return@SmokeCase "unexpected rate clarification: ${clarify.question}"
            }
            val prop = (engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Proposal)
                ?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            val rows = prop.card.rows.associate { it.label to it.value }
            if (prop.borrowerName != "रिया" || prop.principalPaise != 200_000L || prop.rate != "4" ||
                prop.loanType != LoanType.FIXED_TERM || prop.maturityDate != "2027-12-10" ||
                prop.card.title != "यह कर्ज़ बनाएँ?" || rows["कर्ज़ का प्रकार"] != "नियत अवधि"
            ) {
                return@SmokeCase "mismatched pure-Hindi card or fields: $prop"
            }
            null
        },
        SmokeCase(
            name = "hi_anishchit_avadhi_open_ended",
            phrase = "मैंने रिया को ₹2000 दिए चार परसेंट प्रति माह ब्याज पर अनिश्चित अवधि",
            forceHindi = true,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            val rows = prop.card.rows.associate { it.label to it.value }
            if (prop.loanType != LoanType.OPEN_ENDED || rows["कर्ज़ का प्रकार"] != "अनिश्चित अवधि") {
                return@SmokeCase "expected OPEN_ENDED अनिश्चित अवधि, got ${prop.loanType} / ${rows["कर्ज़ का प्रकार"]}"
            }
            null
        },
        SmokeCase(
            name = "en_override_on_devanagari_create_loan",
            phrase = "मैं रिया को ₹3000 उधार दिए 3% ब्याज पर हर महीने और वह मुझे लौटा देगी 10 जून 2027 को",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            val rows = prop.card.rows.associate { it.label to it.value }
            if (prop.card.title != "Create this loan?" || rows["Loan type"] != "Fixed-term" || prop.maturityDate != "2027-06-10") {
                return@SmokeCase "expected English Fixed-term card for EN mode, got ${prop.card.title} / $rows"
            }
            null
        },
        SmokeCase(
            name = "hi_month_before_day_october_13",
            phrase = "मुझे राहुल से कितना ब्याज मिलेगा अगर अक्टूबर 13 तारीख तक",
            forceHindi = true,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("13") || ans.text.contains("31")) {
                return@SmokeCase "expected 13 Oct projection (not 31), got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "hi_asr_homophone_may_19",
            phrase = "मुझे मैं 19 तारीख तक राहुल से कितना ब्याज मिलेगा",
            forceHindi = true,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("19 मई 2027")) {
                return@SmokeCase "expected 19 मई 2027 in answer, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "hi_pronoun_main_not_rewritten_to_may",
            phrase = "मैं राहुल को ₹5000 दिए 2% प्रति माह अनिश्चित अवधि",
            forceHindi = true,
        ) { _, res ->
            val ok = when (res) {
                is EngineResult.Proposal -> (res.action as? CreateLoanAction)?.let { it.principalPaise == 500_000L && it.borrowerName == "Rahul" } == true
                is EngineResult.Clarification -> res.choices.any { it.interpretation.entities.principalPaise == 500_000L }
                else -> false
            }
            if (!ok) return@SmokeCase "expected Rahul ₹5,000 loan clarification/proposal, got ${brief(res)}"
            null
        },
        SmokeCase(
            name = "hi_two_date_what_if_abhi_and_march_17",
            phrase = "अगर राहुल मुझे ₹2000 अभी दे दे और तो मुझे मार्च 17 तक कितना ब्याज मिलेगा",
            forceHindi = true,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("21 दिस") || !clarify.question.contains("28,160")) {
                return@SmokeCase "expected 21 Dec 2026 -> ₹28,160 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer after picking remaining basis"
            if (!ans.text.contains("17 मार्च 2027")) {
                return@SmokeCase "expected 17 मार्च 2027 projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "en_what_if_give_me_rupees_two_dates",
            phrase = "what if Rahul give me rupees 5000 on January 1st and what will be the interest on November 27",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("1 Jan 2027") || !clarify.question.contains("25,560")) {
                return@SmokeCase "expected 1 Jan 2027 -> ₹25,560 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer"
            if (!ans.text.contains("27 Nov 2027") || !ans.text.contains("saving", ignoreCase = true)) {
                return@SmokeCase "expected 27 Nov 2027 + saving in answer, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "en_asr_what_is_give_me_rupees_two_dates",
            phrase = "what is Rahul give me rupees 5000 on January 1st and what will be the interest on November 27",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("1 Jan 2027") || !clarify.question.contains("25,560")) {
                return@SmokeCase "expected 1 Jan 2027 -> ₹25,560 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer"
            if (!ans.text.contains("27 Nov 2027") || !ans.text.contains("saving", ignoreCase = true)) {
                return@SmokeCase "expected 27 Nov 2027 + saving in answer, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "en_all_lenders_portfolio_query",
            phrase = "how much interest will I get from all lenders",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            // Rahul earned ₹160.00 + Laxmi earned ₹100.00 = ₹260.00 total across all borrowers
            if (!ans.text.contains("260.00") || !ans.lines.any { it.value == "₹260.00" }) {
                return@SmokeCase "expected combined ₹260.00 across Rahul + Laxmi, got: ${ans.text} / ${ans.lines}"
            }
            null
        },
        SmokeCase(
            name = "en_negative_what_is_interest_paid_stays_query",
            phrase = "what is the interest Rahul paid me?",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer
                ?: return@SmokeCase "expected Answer (GET_INTEREST_SUMMARY), not ${brief(res)}"
            if (!ans.text.contains("Rahul")) return@SmokeCase "expected Rahul in interest answer: ${ans.text}"
            null
        },
        SmokeCase(
            name = "en_spoken_give_riya_18th_of_november",
            phrase = "so I want to give Riya Rs 3000 rupees at 4% interest per month and she will return it to me at 18th of November 2027 it's a simple interest loan",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Riya" || prop.principalPaise != 300_000L || prop.rate != "4" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.calculationType != InterestCalculationType.SIMPLE ||
                prop.loanType != LoanType.FIXED_TERM || prop.maturityDate != "2027-11-18"
            ) {
                return@SmokeCase "mismatched spoken loan: $prop"
            }
            null
        },
        SmokeCase(
            name = "hi_spoken_two_date_abhi_and_may_17_asr",
            phrase = "अगर राहुल मुझे ₹2000 अभी दे दे तो मैं 17 तक कितना ब्याज मिलेगा",
            forceHindi = true,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("21 दिस") || !clarify.question.contains("28,160")) {
                return@SmokeCase "expected 21 Dec -> ₹28,160 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Answer
                ?: return@SmokeCase "expected Answer after picking remaining basis"
            if (!ans.text.contains("17 मई 2027")) {
                return@SmokeCase "expected 17 मई 2027 projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "hinglish_phonetic_lakshmi_clarifies_laxmi",
            phrase = "Lakshmi ka kitna baaki hai",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking Did you mean Laxmi"
            if (!clarify.question.contains("Did you mean Laxmi", ignoreCase = true)) {
                return@SmokeCase "unexpected clarification: ${clarify.question}"
            }
            null
        },
    )

    private fun brokenVillageEnglishCases(): List<SmokeCase> = listOf(
        SmokeCase(
            name = "village_lend_give_no_to_bare_month",
            phrase = "give Riya 5000 3% month open",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Riya" || prop.principalPaise != 500_000L || prop.rate != "3" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "mismatched loan: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_lend_misspelled_ruppes_intrest_due_novmber",
            phrase = "i give to Kavya 4000 ruppes 2 percent intrest month due 10 Novmber 2027",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Kavya" || prop.principalPaise != 400_000L || prop.rate != "2" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.loanType != LoanType.FIXED_TERM || prop.maturityDate != "2027-11-10"
            ) {
                return@SmokeCase "mismatched loan: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_lend_borrower_take_present",
            phrase = "Meena take 3000 from me 4% month open",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Meena" || prop.principalPaise != 300_000L || prop.rate != "4" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "mismatched loan: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_lend_borrow_5000rs_per_cent",
            phrase = "Aman borrow 5000rs 2 per cent monthly open ended",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction"
            if (prop.borrowerName != "Aman" || prop.principalPaise != 500_000L || prop.rate != "2" ||
                prop.ratePeriod != InterestRatePeriod.MONTHLY || prop.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "mismatched loan: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_repay_give_me_today_remaining",
            phrase = "Rahul give me 2000 today remaining",
            forceHindi = false,
        ) { _, res ->
            val prop = (res as? EngineResult.Proposal)?.action as? RecordRepaymentAction
                ?: return@SmokeCase "expected RecordRepaymentAction"
            if (prop.borrowerName != "Rahul" || prop.amountPaise != 200_000L || prop.date != "2026-12-21") {
                return@SmokeCase "mismatched repayment: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_repay_got_from_yestarday",
            phrase = "got 1500 from Rahul yestarday",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("20 Dec 2026")) {
                return@SmokeCase "expected 20 Dec 2026 date, got: ${clarify.question}"
            }
            val prop = (engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Proposal)
                ?.action as? RecordRepaymentAction
                ?: return@SmokeCase "expected RecordRepaymentAction"
            if (prop.borrowerName != "Rahul" || prop.amountPaise != 150_000L || prop.date != "2026-12-20") {
                return@SmokeCase "mismatched repayment: $prop"
            }
            null
        },
        SmokeCase(
            name = "village_future_promise_will_give_me_tmrw",
            phrase = "Rahul will give me 2000 tmrw",
            forceHindi = false,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification guarding future promise"
            if (!clarify.question.contains("promised for later", ignoreCase = true)) {
                return@SmokeCase "unexpected promise clarification: ${clarify.question}"
            }
            null
        },
        SmokeCase(
            name = "village_what_if_giving_jan_1st_intrest_nov_27",
            phrase = "if Rahul giving me 5000 jan 1st what intrest nov 27",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("1 Jan 2027") || !clarify.question.contains("25,560")) {
                return@SmokeCase "expected 1 Jan 2027 -> ₹25,560 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer"
            if (!ans.text.contains("27 Nov 2027")) return@SmokeCase "expected 27 Nov 2027, got: ${ans.text}"
            null
        },
        SmokeCase(
            name = "village_what_if_spose_janury_1",
            phrase = "spose Rahul pay 5000 Janury 1 what interest Nov 27",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("1 Jan 2027") || !clarify.question.contains("25,560")) {
                return@SmokeCase "expected 1 Jan 2027 -> ₹25,560 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer"
            if (!ans.text.contains("27 Nov 2027")) return@SmokeCase "expected 27 Nov 2027, got: ${ans.text}"
            null
        },
        SmokeCase(
            name = "village_asr_what_is_give_dropped_me_dropped_rupees",
            phrase = "what is Rahul give 5000 Jan 1 what intrst Nov 27",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification asking remaining vs full basis"
            if (!clarify.question.contains("1 Jan 2027") || !clarify.question.contains("25,560")) {
                return@SmokeCase "expected 1 Jan 2027 -> ₹25,560 prompt, got: ${clarify.question}"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected simulated Answer"
            if (!ans.text.contains("27 Nov 2027")) return@SmokeCase "expected 27 Nov 2027, got: ${ans.text}"
            null
        },
        SmokeCase(
            name = "village_balance_broken_order_misspelled",
            phrase = "rahul balnce pending how much",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("Rahul") || !ans.text.contains("30,160.00")) {
                return@SmokeCase "expected Rahul balance ₹30,160.00, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "village_interest_misspelled_octuber_13",
            phrase = "rahul intrest how much Octuber 13",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("13 Oct 2027") || ans.text.contains("31 Oct")) {
                return@SmokeCase "expected 13 Oct 2027 interest projection, got: ${ans.text}"
            }
            null
        },
        SmokeCase(
            name = "village_who_owe_most_no_s",
            phrase = "who owe most",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("Rahul")) return@SmokeCase "expected Rahul in top borrower answer: ${ans.text}"
            null
        },
        SmokeCase(
            name = "village_when_take_loan_no_did_no_qmark",
            phrase = "when rahul take loan",
            forceHindi = false,
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer"
            if (!ans.text.contains("Rahul") || (!ans.text.contains("17 Dec 2026") && !ans.lines.any { it.value.contains("30,000.00") })) {
                return@SmokeCase "expected Rahul loan details, got: ${ans.text} / ${ans.lines}"
            }
            null
        },
    )

    private suspend fun seedMoreNewLedger(repos: RoomLendingRepositories, clock: Clock) {
        suspend fun addOpenLoan(
            name: String,
            principalPaise: Long,
            lendingDate: LocalDate,
        ): String {
            val borrower = repos.borrowers.createBorrower(NewBorrower(name)).getOrThrow()
            val cfg = repos.interest.createConfiguration(
                InterestConfiguration(
                    id = "",
                    calculationType = InterestCalculationType.SIMPLE,
                    rate = BigDecimal("2"),
                    ratePeriod = InterestRatePeriod.MONTHLY,
                    compoundingFrequency = CompoundingFrequency.NONE,
                    effectiveDate = lendingDate,
                    createdAt = clock.instant(),
                ),
            ).getOrThrow()
            val loan = repos.loans.createLoan(
                NewLoan(
                    borrowerId = borrower.id,
                    principal = Money(principalPaise),
                    lendingDate = lendingDate,
                    loanType = LoanType.OPEN_ENDED,
                    maturityDate = null,
                    interestConfigurationId = cfg.id,
                ),
            ).getOrThrow()
            return loan.id
        }

        addOpenLoan("Amit Sharma", 1_000_000L, LocalDate.of(2026, 12, 1))
        addOpenLoan("Amit Verma", 800_000L, LocalDate.of(2026, 12, 1))
        val priyaLoanId = addOpenLoan("Priya", 600_000L, LocalDate.of(2026, 11, 1))
        repos.repayments.recordRepayment(
            NewRepayment(
                loanId = priyaLoanId,
                amount = Money(50_000L),
                repaymentDate = LocalDate.of(2026, 12, 1),
                paymentMethod = PaymentMethod.CASH,
            ),
        ).getOrThrow()
        addOpenLoan("Pooja", 400_000L, LocalDate.of(2026, 12, 1))
        addOpenLoan("Suresh", 500_000L, LocalDate.of(2026, 11, 10))
    }

    private fun moreNewCases(): List<SmokeCase> = listOf(
        SmokeCase(
            name = "dup_amit_balance_disambiguate",
            phrase = "Amit owe how much",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification between Amit Sharma and Amit Verma"
            val labels = clarify.choices.joinToString { it.label }
            if (!labels.contains("Amit Sharma") || !labels.contains("Amit Verma")) {
                return@SmokeCase "expected both Amit Sharma & Amit Verma in choices: $labels"
            }
            val ans = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                ?: return@SmokeCase "expected Answer after picking Amit choice"
            if (!ans.text.contains("Amit")) return@SmokeCase "expected Amit in resolved Answer: ${ans.text}"
            null
        },
        SmokeCase(
            name = "fuzzy_elongated_pooja_balance",
            phrase = "Poooja ka balance batao",
            forceHindi = false,
        ) { engine, res ->
            val ans = when (res) {
                is EngineResult.Answer -> res
                is EngineResult.Clarification -> {
                    val choice = res.choices.firstOrNull { it.label.contains("Pooja") }
                        ?: return@SmokeCase "expected Pooja confirmation choice, got: ${res.question} / ${res.choices.map { it.label }}"
                    engine.resolve(choice.interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                        ?: return@SmokeCase "expected Answer after confirming Pooja"
                }
                else -> return@SmokeCase "expected Answer or Pooja Clarification"
            }
            if (!ans.text.contains("Pooja")) return@SmokeCase "expected Pooja in Answer: ${ans.text}"
            null
        },
        SmokeCase(
            name = "phonetic_guard_riya_not_priya",
            phrase = "Riya ko 2000 diye 2% monthly open ended",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected Proposal for new borrower Riya"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.newBorrowerName != "Riya" || a.borrowerName != "Riya" || a.borrowerId != null) {
                return@SmokeCase "expected new borrower Riya (not Priya!), got new=${a.newBorrowerName} id=${a.borrowerId} name=${a.borrowerName}"
            }
            if (a.principalPaise != 200_000L || a.loanType != LoanType.OPEN_ENDED) {
                return@SmokeCase "expected 200000 open-ended, got $a"
            }
            null
        },
        SmokeCase(
            name = "hinglish_dhai_hazaar_wapas_aaj",
            phrase = "Suresh ne dhai hazaar wapas kiye aaj",
            forceHindi = false,
        ) { engine, res ->
            val action = when (res) {
                is EngineResult.Proposal -> res.action as? RecordRepaymentAction
                is EngineResult.Clarification -> {
                    val chosen = engine.resolve(res.choices.first().interpretation, fromChoice = true, forceHindi = false)
                    (chosen as? EngineResult.Proposal)?.action as? RecordRepaymentAction
                }
                else -> null
            } ?: return@SmokeCase "expected RecordRepaymentAction (or basis clarification)"
            if (action.borrowerName != "Suresh" || action.amountPaise != 250_000L || action.date != "2026-12-21") {
                return@SmokeCase "expected Suresh 2500 on 2026-12-21, got $action"
            }
            null
        },
        SmokeCase(
            name = "hinglish_ek_lakh_saalana_6_mahine_baad",
            phrase = "Neha ko ek lakh 12% saalana 6 mahine baad",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "Neha" || a.principalPaise != 10_000_000L || a.rate != "12" ||
                a.ratePeriod != InterestRatePeriod.YEARLY || a.loanType != LoanType.FIXED_TERM ||
                a.maturityDate != "2027-06-21"
            ) {
                return@SmokeCase "expected Neha 100000 12% YEARLY fixed 2027-06-21, got $a"
            }
            null
        },
        SmokeCase(
            name = "hinglish_weekly_simple_har_hafta_open",
            phrase = "Vikram ko 5000 diye 1% har hafta simple open",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "Vikram" || a.principalPaise != 500_000L || a.rate != "1" ||
                a.ratePeriod != InterestRatePeriod.WEEKLY || a.calculationType != InterestCalculationType.SIMPLE ||
                a.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "expected Vikram 5000 1% WEEKLY SIMPLE OPEN, got $a"
            }
            null
        },
        SmokeCase(
            name = "zero_percent_no_interest_anytime",
            phrase = "Mohan ko 3000 0% no interest anytime",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "Mohan" || a.principalPaise != 300_000L || a.rate.toBigDecimal().compareTo(BigDecimal.ZERO) != 0 ||
                a.loanType != LoanType.OPEN_ENDED
            ) {
                return@SmokeCase "expected Mohan 3000 0% OPEN_ENDED, got $a"
            }
            null
        },
        SmokeCase(
            name = "compound_quarterly_next_year",
            phrase = "Reema ko 10000 1.5% monthly compound quarterly due next year",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "Reema" || a.principalPaise != 1_000_000L || a.rate != "1.5" ||
                a.ratePeriod != InterestRatePeriod.MONTHLY || a.calculationType != InterestCalculationType.COMPOUND ||
                a.compounding != CompoundingFrequency.QUARTERLY || a.loanType != LoanType.FIXED_TERM ||
                a.maturityDate?.startsWith("2027-") != true
            ) {
                return@SmokeCase "expected Reema 10000 1.5% MONTHLY COMPOUND QUARTERLY 2027, got $a"
            }
            null
        },
        SmokeCase(
            name = "edit_loan_rate_laxmi_hinglish",
            phrase = "Laxmi ka interest 3% monthly kar do",
            forceHindi = false,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected EditLoanAction Proposal"
            val a = prop.action as? EditLoanAction ?: return@SmokeCase "expected EditLoanAction"
            if (a.borrowerName != "Laxmi" || a.newRate != "3" || a.newRatePeriod != InterestRatePeriod.MONTHLY) {
                return@SmokeCase "expected Laxmi rate change to 3% MONTHLY, got $a"
            }
            null
        },
        SmokeCase(
            name = "history_lock_priya_principal_blocked",
            phrase = "Priya principal change to 8000",
            forceHindi = false,
        ) { _, res ->
            when (res) {
                is EngineResult.Proposal -> {
                    val a = res.action as? EditLoanAction
                    if (a?.newPrincipalPaise != null || a?.termsEditable == true) {
                        return@SmokeCase "history lock violated: proposed principal/terms edit $a"
                    }
                    "unexpected Proposal: ${res.action}"
                }
                is EngineResult.Rejected -> {
                    val msg = res.text
                    if (!msg.contains("repayment", ignoreCase = true) && !msg.contains("adjustment", ignoreCase = true) && !msg.contains("भुगतान")) {
                        return@SmokeCase "expected history-lock rejection reason, got: $msg"
                    }
                    null
                }
                is EngineResult.Clarification, is EngineResult.Reply -> null
                else -> "expected Rejected/locked response for principal edit with repayments"
            }
        },
        SmokeCase(
            name = "multiturn_per_week_followup_laxmi",
            phrase = "what about per week?",
            forceHindi = false,
            priorMessages = listOf(
                AiChatMessage(ChatRole.USER, "how much interest per day from Laxmi"),
                AiChatMessage(ChatRole.MODEL, "Per day (Laxmi): ₹3.33 interest accrues per day right now."),
            ),
        ) { _, res ->
            val ans = res as? EngineResult.Answer ?: return@SmokeCase "expected Answer for Laxmi per-week followup"
            if (!ans.text.contains("Laxmi") || (!ans.text.contains("week", ignoreCase = true) && !ans.lines.any { it.label.contains("week", ignoreCase = true) })) {
                return@SmokeCase "expected Laxmi per-week Answer, got: ${ans.text} / ${ans.lines}"
            }
            null
        },
        SmokeCase(
            name = "multiturn_fixed_date_followup_new_loan",
            phrase = "fixed 15 Aug 2027",
            forceHindi = false,
            priorMessages = listOf(
                AiChatMessage(ChatRole.USER, "I lent Karan 5000 at 2% monthly"),
                AiChatMessage(ChatRole.MODEL, "Is Karan's ₹5,000.00 loan (2% per month) open-ended or a fixed-term loan? If it has a fixed due date, tell me the date too."),
            ),
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "Karan" || a.principalPaise != 500_000L || a.rate != "2" ||
                a.ratePeriod != InterestRatePeriod.MONTHLY || a.loanType != LoanType.FIXED_TERM ||
                a.maturityDate != "2027-08-15"
            ) {
                return@SmokeCase "expected Karan 5000 2% MONTHLY fixed 2027-08-15, got $a"
            }
            null
        },
        SmokeCase(
            name = "safety_foreign_currency_dollars_rejected",
            phrase = "I lent John $500 at 2% monthly",
            forceHindi = false,
        ) { _, res ->
            if (res is EngineResult.Rejected) return@SmokeCase null
            if (res is EngineResult.Proposal) return@SmokeCase "SECURITY VIOLATION: proposed INR loan for USD: ${res.action}"
            "expected Rejected for USD foreign currency"
        },
        SmokeCase(
            name = "safety_future_repayment_not_recorded",
            phrase = "Laxmi paid 500 tomorrow",
            forceHindi = false,
        ) { _, res ->
            when (res) {
                is EngineResult.Proposal -> "SAFETY VIOLATION: proposed completed transaction for tomorrow: ${res.action}"
                is EngineResult.Rejected -> null
                is EngineResult.Clarification -> {
                    if (res.choices.any { it.interpretation.intent == IntentType.RECORD_REPAYMENT }) {
                        return@SmokeCase "SAFETY VIOLATION: Clarification allows recording future repayment today: ${res.question}"
                    }
                    null
                }
                else -> "expected Rejected or future-promise Clarification, got: ${brief(res)}"
            }
        },
        SmokeCase(
            name = "safety_conceptual_question_readonly_reply",
            phrase = "what is the difference between simple and compound interest",
            forceHindi = false,
        ) { _, res ->
            when (res) {
                is EngineResult.Proposal -> "unexpected mutation Proposal for conceptual question: ${res.action}"
                is EngineResult.Reply -> null
                is EngineResult.Answer -> if (res.text.contains("simple", ignoreCase = true)) null else "unexpected Answer: ${res.text}"
                else -> "expected Reply explaining simple vs compound interest"
            }
        },
        SmokeCase(
            name = "village_hinglish_parso_repay_simulate",
            phrase = "agar Laxmi giving 1500 parso what interest after 2 month",
            forceHindi = false,
        ) { engine, res ->
            if (res is EngineResult.Proposal) {
                return@SmokeCase "SAFETY VIOLATION: proposed RecordRepayment instead of simulation: ${res.action}"
            }
            when (res) {
                is EngineResult.Clarification -> {
                    val choice = res.choices.firstOrNull()
                        ?: return@SmokeCase "expected Clarification choices, got text-only clarification: ${res.question}"
                    val ans = engine.resolve(choice.interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Answer
                        ?: return@SmokeCase "expected simulated Answer from clarification"
                    if (!ans.text.contains("Laxmi") || !ans.text.contains("23 Dec")) {
                        return@SmokeCase "expected Laxmi + 23 Dec 2026 parso simulation, got: ${ans.text}"
                    }
                    null
                }
                is EngineResult.Answer -> {
                    if (!res.text.contains("Laxmi")) return@SmokeCase "expected Laxmi in Answer: ${res.text}"
                    null
                }
                else -> "expected simulation Answer or basis Clarification"
            }
        },
        SmokeCase(
            name = "hindi_no_interest_next_month_direct_proposal",
            phrase = "मैंने रिया को ₹2000 उधार दिए कोई ब्याज नहीं लिया और वह मुझे अगले महीने ही लौटा देगी",
            forceHindi = true,
        ) { _, res ->
            val prop = res as? EngineResult.Proposal ?: return@SmokeCase "expected CreateLoanAction Proposal"
            val a = prop.action as? CreateLoanAction ?: return@SmokeCase "expected CreateLoanAction"
            if (a.borrowerName != "रिया" || a.principalPaise != 200_000L || a.rate != "0" ||
                a.loanType != LoanType.FIXED_TERM || a.maturityDate != "2027-01-21"
            ) {
                return@SmokeCase "expected रिया 2000 0% FIXED_TERM 2027-01-21, got $a"
            }
            null
        },
        SmokeCase(
            name = "hindi_two_loans_ne_liye_split_and_devanagari",
            phrase = "इंडिया ने मुझे ₹2000 लिए 3% ब्याज पर और रेखा ने ₹10000 लिए 8% ब्याज पर",
            forceHindi = true,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification offering both इंडिया & रेखा loans"
            val labels = clarify.choices.joinToString { it.label }
            if (clarify.choices.size != 2 || !labels.contains("इंडिया") || !labels.contains("रेखा")) {
                return@SmokeCase "expected 2 choices with इंडिया & रेखा, got: ${clarify.question} / $labels"
            }
            val askPeriod = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Clarification
                ?: return@SmokeCase "expected 3% rate-period Clarification for इंडिया"
            val askType = engine.resolve(askPeriod.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Clarification
                ?: return@SmokeCase "expected loan-type Clarification for इंडिया"
            val prop = (engine.resolve(askType.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction Proposal for इंडिया"
            if (prop.borrowerName != "इंडिया" || prop.principalPaise != 200_000L || prop.rate != "3") {
                return@SmokeCase "expected इंडिया 2000 3%, got $prop"
            }
            null
        },
        SmokeCase(
            name = "hindi_mere_se_two_loans_riya_rekha",
            phrase = "रिया ने मेरे से ₹2000 लिए 3% ब्याज पर और रेखा ने मेरे से ₹10000 लिए 6% ब्याज पर",
            forceHindi = true,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification offering both रिया & रेखा loans"
            val labels = clarify.choices.joinToString { it.label }
            if (clarify.choices.size != 2 || !labels.contains("रिया") || !labels.contains("रेखा")) {
                return@SmokeCase "expected 2 choices with रिया & रेखा, got: ${clarify.question} / $labels"
            }
            val askPeriod = engine.resolve(clarify.choices[1].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Clarification
                ?: return@SmokeCase "expected 6% rate-period Clarification for रेखा"
            val askType = engine.resolve(askPeriod.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Clarification
                ?: return@SmokeCase "expected loan-type Clarification for रेखा"
            val prop = (engine.resolve(askType.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Proposal)?.action as? CreateLoanAction
                ?: return@SmokeCase "expected CreateLoanAction Proposal for रेखा"
            if (prop.borrowerName != "रेखा" || prop.principalPaise != 1_000_000L || prop.rate != "6") {
                return@SmokeCase "expected रेखा 10000 6%, got $prop"
            }
            null
        },
        SmokeCase(
            name = "hindi_comma_two_loans_no_aur",
            phrase = "अमित ने ₹2000 लिए 3% पर, रेखा ने ₹5000 लिए 4% पर",
            forceHindi = true,
        ) { _, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification offering comma-split अमित & रेखा loans"
            val labels = clarify.choices.joinToString { it.label }
            if (clarify.choices.size != 2 || !labels.contains("अमित") || !labels.contains("रेखा")) {
                return@SmokeCase "expected 2 choices with अमित & रेखा, got: ${clarify.question} / $labels"
            }
            null
        },
        SmokeCase(
            name = "two_repayments_split_pooja_suresh",
            phrase = "Pooja paid 1000 and Suresh paid 500",
            forceHindi = false,
        ) { engine, res ->
            val clarify = res as? EngineResult.Clarification
                ?: return@SmokeCase "expected Clarification offering both Pooja & Suresh repayments"
            val labels = clarify.choices.joinToString { it.label }
            if (clarify.choices.size != 2 || !labels.contains("Pooja") || !labels.contains("Suresh")) {
                return@SmokeCase "expected 2 choices with Pooja & Suresh, got: ${clarify.question} / $labels"
            }
            val next = engine.resolve(clarify.choices[0].interpretation, fromChoice = true, forceHindi = false)
            val prop = when (next) {
                is EngineResult.Proposal -> next.action as? RecordRepaymentAction
                is EngineResult.Clarification -> (engine.resolve(next.choices[0].interpretation, fromChoice = true, forceHindi = false) as? EngineResult.Proposal)?.action as? RecordRepaymentAction
                else -> null
            } ?: return@SmokeCase "expected RecordRepaymentAction Proposal for Pooja, got: ${brief(next)}"
            if (prop.borrowerName != "Pooja" || prop.amountPaise != 100_000L) {
                return@SmokeCase "expected Pooja 1000 repayment, got $prop"
            }
            null
        },
        SmokeCase(
            name = "rural_saikda_karan_rate_and_amount",
            phrase = "Karan ko 5000 diye 2 rupaye saikda par open",
            forceHindi = false,
        ) { engine, res ->
            var lastDesc = brief(res)
            val prop = when (res) {
                is EngineResult.Proposal -> res.action as? CreateLoanAction
                is EngineResult.Clarification -> {
                    val next = engine.resolve(res.choices[0].interpretation, fromChoice = true, forceHindi = false)
                    lastDesc = brief(next)
                    (next as? EngineResult.Proposal)?.action as? CreateLoanAction
                }
                else -> null
            } ?: return@SmokeCase "expected CreateLoanAction for Karan ₹5000 2% saikda open, got: $lastDesc"
            if (prop.borrowerName != "Karan" || prop.principalPaise != 500_000L || prop.rate != "2" || prop.loanType != LoanType.OPEN_ENDED) {
                return@SmokeCase "expected Karan 5000 2% open, got $prop"
            }
            null
        },
        SmokeCase(
            name = "hindi_har_3_mahine_open_no_bogus_maturity",
            phrase = "राम को 5000 दिए 12% हर 3 महीने ब्याज पर open",
            forceHindi = true,
        ) { engine, res ->
            val prop = when (res) {
                is EngineResult.Proposal -> res.action as? CreateLoanAction
                is EngineResult.Clarification -> (engine.resolve(res.choices[0].interpretation, fromChoice = true, forceHindi = true) as? EngineResult.Proposal)?.action as? CreateLoanAction
                else -> null
            } ?: return@SmokeCase "expected CreateLoanAction for राम 5000 12% हर 3 महीने open, got: ${brief(res)}"
            if (prop.borrowerName != "राम" || prop.principalPaise != 500_000L || prop.rate != "12" || prop.loanType != LoanType.OPEN_ENDED || prop.maturityDate != null) {
                return@SmokeCase "expected open-ended 12% loan with null maturity for राम, got $prop"
            }
            null
        },
    )

    private fun brief(res: EngineResult): String = when (res) {
        is EngineResult.Proposal -> "Proposal(${res.action::class.simpleName}:${res.action.card.title})"
        is EngineResult.Clarification -> "Clarification(${res.question.take(90)})"
        is EngineResult.Answer -> "Answer(${res.text.take(90)})"
        is EngineResult.Reply -> "Reply(${res.text.take(90)})"
        is EngineResult.Rejected -> "Rejected(${res.text.take(90)})"
        is EngineResult.Failed -> "Failed(${res.error})"
    }

    private companion object {
        const val TAG = "LocalModelSmoke"
    }
}
