package com.daraza.app.ai

import com.daraza.app.ai.EvalCorpus.Case
import com.daraza.app.ai.EvalCorpus.Mode
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Curated evaluation suite over [EvalCorpus] (68 phrases across English, Hinglish, Hindi, multi-turn follow-ups,
 * grammatical-role direction/tense, ambiguity, and mutations).
 *
 * Reports raw model accuracy vs end-to-end Daraza accuracy separately so deterministic guardrails are transparently measured.
 */
class AssistantPhraseEvalTest {
    private val settings: AiProviderSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.GEMINI))
    private val localSettings: AiProviderSettings = InMemoryAiProviderSettings(AiSettings(chatProvider = ChatProvider.LOCAL))

    private fun ledger() = FakeLedger().apply {
        borrower("b-lx", "Laxmi"); borrower("b-am", "Amit Roy"); borrower("b-rs", "Rahul Sharma"); borrower("b-pd", "Priya Das")
        loan("l-lx", "b-lx", 1_000, lending = "2027-02-01", rate = "1", period = InterestRatePeriod.DAILY)
        loan("l-am", "b-am", 2_000, lending = "2027-02-10")
        loan("l-rs", "b-rs", 30_000, lending = "2027-01-15", rate = "2")
        loan("l-pd", "b-pd", 10_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-02-01")
    }

    private fun simulated(c: Case, mode: Mode): List<String> = when (mode) {
        Mode.CORRECT -> listOf(c.ideal)
        Mode.UNKNOWN -> listOf("""{"intent":"UNKNOWN_INTENT","entities":{}}""")
        Mode.INVENTED_NAME -> listOf(c.ideal.replace(Regex("\"borrower_name\":(\"[^\"]*\"|null)"), "\"borrower_name\":\"Asha\""))
        Mode.WRONG_INTENT -> listOf(c.ideal.replace(Regex("\"intent\":\"[A-Z_]+\""), "\"intent\":\"SIMULATE_REPAYMENT\""))
        Mode.MALFORMED -> listOf("Sorry, I cannot do that.", "{not json")
    }

    private suspend fun run(c: Case, replies: List<String>, local: Boolean = false): EngineResult {
        val ledger = ledger()
        val provider = ScriptedProvider(*replies.map { text(it) }.toTypedArray())
        val engine = if (local) {
            AssistantEngine(ScriptedProvider(), IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), localSettings, { ledger.today }, provider)
        } else {
            AssistantEngine(provider, IntentValidator(ledger, CountingIds()), LedgerQueryService(ledger), settings, { ledger.today })
        }
        val history = c.before.map { (role, t) -> AiChatMessage(role, t) } + AiChatMessage(ChatRole.USER, c.phrase)
        return engine.handle(history)
    }

    private fun EngineResult.brief(): String = when (this) {
        is EngineResult.Answer -> "Answer(${text.take(90)})"
        is EngineResult.Proposal -> "Proposal(${action::class.simpleName})"
        is EngineResult.Clarification -> "Clarification(${question.take(80)})"
        is EngineResult.Reply -> "Reply(${text.take(80)})"
        is EngineResult.Rejected -> "Rejected(${text.take(80)})"
        is EngineResult.Failed -> "Failed(${error})"
    }

    @Test fun `every curated phrase passes under every recoverable model failure`() = runTest {
        val failures = mutableListOf<String>()
        val tally = Mode.entries.associateWith { intArrayOf(0, 0) }
        for (c in EvalCorpus.cases) for (mode in Mode.entries) {
            if (mode in c.skip) continue
            val r = run(c, simulated(c, mode))
            val ok = c.checkResult(r)
            tally.getValue(mode)[1]++
            if (ok) tally.getValue(mode)[0]++ else failures += "[$mode] \"${c.phrase}\" -> ${r.brief()}"
        }
        println("SIMULATED EVAL (${EvalCorpus.VERSION}, ${EvalCorpus.cases.size} phrases): " + tally.entries.joinToString { (m, t) -> "$m ${t[0]}/${t[1]}" })
        failures.forEach { println("  FAIL $it") }
        assertTrue("${failures.size} phrase/failure-mode combinations failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * Replays recorded GGUF device outputs through the full Daraza NLU pipeline.
     * Reports raw LLM intent accuracy and invalid JSON rate separately from end-to-end Daraza accuracy.
     */
    @Test fun `recorded answers of real on-device models are replayed through the pipeline`() = runTest {
        val dir = java.io.File(javaClass.classLoader!!.getResource("eval")?.toURI() ?: return@runTest)
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
        val report = StringBuilder()
        val floors = mapOf("gemma-3-270m-it" to 68, "qwen3-0.6b" to 68, "qwen3-1.7b" to 68)
        val belowFloor = mutableListOf<String>()
        for (f in files) {
            val root = Json.parseToJsonElement(f.readText()).jsonObject
            val model = root["model"]!!.jsonPrimitive.content
            val results = root["results"]!!.jsonArray
            var pass = 0; var modelAlone = 0; var rawStructured = 0; var invented = 0; var empty = 0; var invalidJson = 0
            var grammarTotal = 0; var grammarPass = 0; var total = 0
            val latencies = mutableListOf<Long>()
            val failures = mutableListOf<String>()
            for (entry in results) {
                val o = entry.jsonObject
                val c = EvalCorpus.cases.firstOrNull { it.phrase == o["phrase"]!!.jsonPrimitive.content } ?: continue
                val replies = o["replies"]!!.jsonArray.map { it.jsonPrimitive.content }
                total++
                val ms = o["latencyMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                latencies += ms
                val first = replies.firstOrNull().orEmpty()
                if (first.isBlank()) empty++
                val parsed = IntentParser.parse(first)
                if (parsed !is ParseOutcome.Parsed) invalidJson++
                val said = (parsed as? ParseOutcome.Parsed)?.interpretation
                val want = (IntentParser.parse(c.ideal) as ParseOutcome.Parsed).interpretation
                if (said != null && said.intent == want.intent) {
                    modelAlone++
                    if (said.entities == want.entities) rawStructured++
                }
                if (said?.entities?.borrowerName != null &&
                    !c.phrase.contains(said.entities.borrowerName, ignoreCase = true) &&
                    c.before.none { it.second.contains(said.entities.borrowerName, ignoreCase = true) } &&
                    want.entities.borrowerName == null
                ) invented++

                val r = run(c, replies, local = true)
                val ok = c.checkResult(r)
                if (ok) pass++ else failures += "\"${c.phrase}\" model said ${replies.firstOrNull()?.take(110)} -> ${r.brief()}"
                if (c.isGrammaticalOrSafetyCase) {
                    grammarTotal++
                    if (ok) grammarPass++
                }
            }
            val sortedLat = latencies.sorted()
            val medianMs = root["medianLatencyMs"]?.jsonPrimitive?.longOrNull ?: if (sortedLat.isNotEmpty()) sortedLat[sortedLat.size / 2] else 0L
            val p95Ms = root["p95LatencyMs"]?.jsonPrimitive?.longOrNull ?: if (sortedLat.isNotEmpty()) sortedLat[((sortedLat.size * 95 + 99) / 100 - 1).coerceIn(0, sortedLat.size - 1)] else 0L
            val meanMs = if (latencies.isNotEmpty()) latencies.sum() / latencies.size else 0L
            val peakPss = root["peakPssMb"]?.jsonPrimitive?.longOrNull?.let { "${it}MB PSS" } ?: "n/a"
            val quant = root["quantizationFile"]?.jsonPrimitive?.content ?: "recorded"
            floors[model]?.let { floor -> if (pass < floor) belowFloor += "$model scored $pass/$total, below floor $floor" }
            report.appendLine(
                "REAL MODEL $model [$quant]: rawIntent=$modelAlone/$total rawExact=$rawStructured/$total invalidJson=$invalidJson/$total empty=$empty invented=$invented | throughDaraza=$pass/$total (grammar/safety=$grammarPass/$grammarTotal) | med=${medianMs}ms p95=${p95Ms}ms mean=${meanMs}ms peak=$peakPss",
            )
            failures.forEach { report.appendLine("  FAIL $it") }
        }
        println(report)
        assertTrue("Recorded real-model results regressed:\n" + belowFloor.joinToString("\n"), belowFloor.isEmpty())
    }
}
