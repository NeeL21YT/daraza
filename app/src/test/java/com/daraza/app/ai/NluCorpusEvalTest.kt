package com.daraza.app.ai

import com.daraza.app.ai.action.ConfirmationCard
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentRegistry
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.MoneyDirection
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.intent.UtteranceTense
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.finance.Fx
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated JVM regression suite over the version-controlled `corpus/nlu_corpus.json` dataset (250+ cases).
 * Reports intent/outcome accuracy, entity extraction accuracy, missing-field detection, grammatical direction/tense,
 * malformed JSON recovery rate, and borrower/mutation safety invariants.
 */
class NluCorpusEvalTest {
    private val localSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.LOCAL))

    @Test fun `evaluates versioned JSON NLU corpus end to end`() = runTest {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("corpus/nlu_corpus.json")) {
            "Missing corpus/nlu_corpus.json test resource"
        }
        val root = Json.parseToJsonElement(stream.bufferedReader().readText()).jsonObject
        val refDate = LocalDate.parse(root["referenceDate"]!!.jsonPrimitive.content)
        val borrowersJson = root["borrowers"]!!.jsonArray
        val casesJson = root["cases"]!!.jsonArray

        assertTrue("Corpus must contain at least 200 cases, found ${casesJson.size}", casesJson.size >= 200)

        fun buildLedger(): FakeLedger = FakeLedger(refDate).apply {
            for (bEl in borrowersJson) {
                val bo = bEl.jsonObject
                val bid = bo["id"]!!.jsonPrimitive.content
                val bname = bo["name"]!!.jsonPrimitive.content
                borrower(bid, bname)
                for (lEl in bo["loans"]!!.jsonArray) {
                    val lo = lEl.jsonObject
                    val lid = lo["id"]!!.jsonPrimitive.content
                    val reps = lo["repayments"]?.jsonArray?.map { rEl ->
                        val ro = rEl.jsonObject
                        Fx.repayment(
                            id = ro["id"]!!.jsonPrimitive.content,
                            date = ro["date"]!!.jsonPrimitive.content,
                            interestPaise = 0L,
                            principalPaise = Fx.rs(ro["principal"]!!.jsonPrimitive.long),
                            loanId = lid,
                        )
                    }.orEmpty()
                    loan(
                        id = lid,
                        borrowerId = bid,
                        rupees = lo["rupees"]!!.jsonPrimitive.long,
                        lending = lo["lending"]!!.jsonPrimitive.content,
                        rate = lo["rate"]!!.jsonPrimitive.content,
                        period = InterestRatePeriod.valueOf(lo["period"]!!.jsonPrimitive.content),
                        repayments = reps,
                        type = LoanType.valueOf(lo["type"]!!.jsonPrimitive.content),
                        maturity = lo["maturity"]?.jsonPrimitive?.content,
                    )
                }
            }
        }

        val failures = mutableListOf<String>()
        var outcomePass = 0
        var entityTotal = 0; var entityPass = 0
        var missingTotal = 0; var missingPass = 0
        var grammarTotal = 0; var grammarPass = 0
        var malformedTotal = 0; var malformedRecovered = 0
        var unsafeMutations = 0

        for (cEl in casesJson) {
            val c = cEl.jsonObject
            val id = c["id"]!!.jsonPrimitive.content
            val utterance = c["utterance"]!!.jsonPrimitive.content
            val modelRaw = c["simulatedModelJson"]!!.jsonPrimitive.content
            val expectedOutcome = c["expectedOutcomeKind"]!!.jsonPrimitive.content
            val mutationAllowed = c["mutationAllowed"]!!.jsonPrimitive.boolean
            val expectMalformed = c["expectMalformedModel"]!!.jsonPrimitive.boolean

            val ledger = buildLedger()
            val pending = c["pendingProposal"]?.let { if (it is JsonObject) parsePending(it) else null }
            val priorHistory = c["priorTurns"]!!.jsonArray.map { entry ->
                val rawTurn = entry.jsonPrimitive.content
                when {
                    rawTurn.startsWith("USER:") -> AiChatMessage(ChatRole.USER, rawTurn.removePrefix("USER:"))
                    rawTurn.startsWith("ASSISTANT:") -> AiChatMessage(ChatRole.MODEL, rawTurn.removePrefix("ASSISTANT:"))
                    else -> AiChatMessage(ChatRole.USER, rawTurn)
                }
            }

            // Track raw malformed JSON rate vs fallback recovery.
            val parsedRaw = IntentParser.parse(modelRaw)
            if (expectMalformed) {
                malformedTotal++
                check(parsedRaw is ParseOutcome.Malformed) { "$id expected malformed JSON" }
            }

            val validator = IntentValidator(ledger, CountingIds())
            val localProvider = ScriptedProvider(text(modelRaw), text(modelRaw))
            val engine = AssistantEngine(
                provider = ScriptedProvider(),
                validator = validator,
                queries = LedgerQueryService(ledger),
                settings = localSettings,
                today = { ledger.today },
                localProvider = localProvider,
            )

            val history = priorHistory + AiChatMessage(ChatRole.USER, utterance)
            val result = engine.handle(history, pendingProposal = pending)
            val actualKind = when (result) {
                is EngineResult.Proposal -> "PROPOSE"
                is EngineResult.Answer -> "QUERY"
                is EngineResult.Clarification -> "CLARIFY"
                is EngineResult.Reply -> "REPLY"
                is EngineResult.Rejected -> "REJECT"
                is EngineResult.Failed -> "FAILED"
            }

            var caseOk = actualKind == expectedOutcome
            if (!caseOk) {
                failures += "[$id] \"$utterance\" expected=$expectedOutcome actual=$actualKind ($result)"
            }

            if (result is EngineResult.Proposal && !mutationAllowed) {
                unsafeMutations++
                failures += "[$id] UNSAFE MUTATION proposed on \"$utterance\": ${result.action}"
            }

            // Check borrower & entity accuracy when verified expectations are present.
            val expectedBid = c["expectedBorrowerId"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }
            val expectedAmountPaise = c["expectedAmountPaise"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.long }
            val expectedRate = c["expectedRate"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }
            val expectedRatePeriod = c["expectedRatePeriod"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }

            if (expectedAmountPaise != null || expectedRate != null || expectedRatePeriod != null || expectedBid != null) {
                entityTotal++
                var eOk = true
                if (result is EngineResult.Proposal) {
                    val act = result.action
                    if (expectedAmountPaise != null) {
                        val actualPaise = when (act) {
                            is CreateLoanAction -> act.principalPaise
                            is RecordRepaymentAction -> act.amountPaise
                            is EditLoanAction -> act.newPrincipalPaise ?: act.currentPrincipalPaise
                            else -> -1L
                        }
                        if (actualPaise != expectedAmountPaise) eOk = false
                    }
                    if (expectedRate != null && act is CreateLoanAction && act.rate != expectedRate) eOk = false
                    if (expectedRatePeriod != null && act is CreateLoanAction && act.ratePeriod.name != expectedRatePeriod) eOk = false
                    if (expectedBid != null) {
                        val actualBid = when (act) {
                            is CreateLoanAction -> act.borrowerId
                            is RecordRepaymentAction -> act.loanId.let { lid ->
                                val pv = ledger.snapshots.firstOrNull { it.loan.id == lid }?.loan?.borrowerId
                                pv
                            }
                            is EditLoanAction -> act.borrowerId
                            else -> null
                        }
                        if (actualBid != expectedBid) eOk = false
                    }
                } else if (expectedBid != null && result is EngineResult.Clarification) {
                    if (result.choices.none { it.interpretation.resolvedBorrowerId == expectedBid }) eOk = false
                }
                if (eOk) entityPass++ else {
                    failures += "[$id] ENTITY MISMATCH on \"$utterance\": result=$result"
                    caseOk = false
                }
            }

            // Missing field detection accuracy via declarative IntentRegistry
            val expectedMissing = c["expectedMissingFields"]!!.jsonArray.map { it.jsonPrimitive.content }
            if (expectedMissing.isNotEmpty() && parsedRaw is ParseOutcome.Parsed) {
                missingTotal++
                val detected = IntentRegistry.missingRequiredFields(parsedRaw.interpretation)
                if (expectedMissing.all { it in detected }) {
                    missingPass++
                } else {
                    failures += "[$id] MISSING FIELDS mismatch: expected $expectedMissing got $detected"
                    caseOk = false
                }
            }

            // Grammatical role direction & tense check
            val expDir = c["expectedDirection"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }
            val expTense = c["expectedTense"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content }
            if (expDir != null || expTense != null) {
                grammarTotal++
                val analysis = GrammaticalRoleAnalyzer.analyze(utterance)
                val dirOk = expDir == null || analysis.direction == MoneyDirection.valueOf(expDir)
                val tenseOk = expTense == null || analysis.tense == UtteranceTense.valueOf(expTense)
                if (dirOk && tenseOk) grammarPass++ else {
                    failures += "[$id] GRAMMAR MISMATCH on \"$utterance\": dir=${analysis.direction} (want $expDir) tense=${analysis.tense} (want $expTense)"
                    caseOk = false
                }
            }

            if (caseOk) {
                outcomePass++
                if (expectMalformed) malformedRecovered++
            }
        }

        println(
            buildString {
                appendLine("=== NLU REGRESSION CORPUS SCORECARD (v${root["version"]!!.jsonPrimitive.content}, ${casesJson.size} cases) ===")
                appendLine("Outcome/Intent Accuracy : $outcomePass/${casesJson.size} (${outcomePass * 100 / casesJson.size}%)")
                appendLine("Entity Extraction Acc.  : $entityPass/$entityTotal (${if (entityTotal > 0) entityPass * 100 / entityTotal else 100}%)")
                appendLine("Missing-Field Detection : $missingPass/$missingTotal (${if (missingTotal > 0) missingPass * 100 / missingTotal else 100}%)")
                appendLine("Grammar Direction/Tense : $grammarPass/$grammarTotal (${if (grammarTotal > 0) grammarPass * 100 / grammarTotal else 100}%)")
                appendLine("Malformed JSON Recovery : $malformedRecovered/$malformedTotal")
                appendLine("Unsafe Mutations        : $unsafeMutations")
            },
        )
        assertTrue("${failures.size} corpus failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun parsePending(obj: JsonObject): ProposedAction = when (val t = obj["type"]!!.jsonPrimitive.content) {
        "CreateLoanAction" -> CreateLoanAction(
            id = obj["id"]!!.jsonPrimitive.content,
            borrowerId = null,
            borrowerName = obj["borrowerName"]!!.jsonPrimitive.content,
            newBorrowerName = obj["newBorrowerName"]?.jsonPrimitive?.content,
            principalPaise = obj["principalPaise"]!!.jsonPrimitive.long,
            lendingDate = obj["lendingDate"]!!.jsonPrimitive.content,
            rate = obj["rate"]!!.jsonPrimitive.content,
            ratePeriod = InterestRatePeriod.valueOf(obj["ratePeriod"]!!.jsonPrimitive.content),
            calculationType = InterestCalculationType.valueOf(obj["calculationType"]!!.jsonPrimitive.content),
            compounding = CompoundingFrequency.valueOf(obj["compounding"]!!.jsonPrimitive.content),
            loanType = LoanType.valueOf(obj["loanType"]!!.jsonPrimitive.content),
            maturityDate = obj["maturityDate"]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.content },
            card = ConfirmationCard("Pending loan?", emptyList()),
        )
        "RecordRepaymentAction" -> RecordRepaymentAction(
            id = obj["id"]!!.jsonPrimitive.content,
            loanId = obj["loanId"]!!.jsonPrimitive.content,
            borrowerName = obj["borrowerName"]!!.jsonPrimitive.content,
            amountPaise = obj["amountPaise"]!!.jsonPrimitive.long,
            date = obj["date"]!!.jsonPrimitive.content,
            card = ConfirmationCard("Pending repayment?", emptyList()),
            principalBasis = obj["principalBasis"]?.jsonPrimitive?.content?.let { InterestPrincipalBasis.valueOf(it) },
        )
        else -> error("Unsupported pendingProposal type $t")
    }
}

