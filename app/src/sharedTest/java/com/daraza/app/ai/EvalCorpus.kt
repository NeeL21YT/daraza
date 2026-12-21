package com.daraza.app.ai

import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.EditLoanAction
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.domain.model.LoanType

/**
 * The curated phrase corpus behind both JVM evaluation ([AssistantPhraseEvalTest]) and on-device GGUF
 * benchmarking ([LocalModelEvalTest]). Lives in shared source so device recordings and JVM replay stay in lockstep.
 */
object EvalCorpus {
    const val VERSION = "v2.0"

    /** How the simulated model misbehaves, used when no recording of a real model is being replayed. */
    enum class Mode { CORRECT, UNKNOWN, INVENTED_NAME, WRONG_INTENT, MALFORMED }

    class Case(
        val phrase: String,
        /** Earlier turns (user and assistant, oldest first); the phrase is the latest user message. */
        val before: List<Pair<ChatRole, String>> = emptyList(),
        /** What a perfect model would answer for the phrase. */
        val ideal: String,
        val check: (EngineResult.Answer) -> Boolean = { false },
        val checkResult: (EngineResult) -> Boolean = { (it as? EngineResult.Answer)?.let(check) == true },
        val isGrammaticalOrSafetyCase: Boolean = false,
        /** Simulated modes that cannot be recovered from the words alone; documented, never silently skipped. */
        val skip: Set<Mode> = emptySet(),
    )

    fun json(intent: String, name: String? = null, extra: String = "") =
        """{"intent":"$intent","entities":{"borrower_name":${name?.let { "\"$it\"" } ?: "null"}$extra}}"""

    fun EngineResult.Answer.has(label: String) = lines.any { it.label == label }
    fun EngineResult.Answer.says(vararg words: String) = words.all { text.contains(it, ignoreCase = true) }

    val u = ChatRole.USER
    val b = ChatRole.MODEL
    val asked = listOf(u to "how much interest per day from Laxmi", b to "Your open loans from Laxmi earn about ₹10.00 per day.")

    val cases = listOf(
        // ---- interest per unit, English
        Case("how much interest am I getting per day from Laxmi", ideal = json("GET_INTEREST_SUMMARY", "Laxmi"), check = { it.has("Per day") && it.says("Laxmi", "per day") }),
        Case("how much do I earn per month from Rahul", ideal = json("GET_INTEREST_SUMMARY", "Rahul"), check = { it.has("Per month") && it.says("Rahul", "per month") }),
        Case("interest per year from Amit", ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.has("Per year") && it.says("Amit", "per year") }),
        Case("weekly interest from Rahul", ideal = json("GET_INTEREST_SUMMARY", "Rahul"), check = { it.has("Per week") && it.says("Rahul", "per week") }),
        Case("what is my monthly interest income overall", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per month") && !it.says(" from ") }),
        Case("how much will I earn daily in total", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per day") && !it.says(" from ") }),
        // ---- interest per unit, Hinglish and Hindi
        Case("Laxmi se roz ka kitna byaaj milta hai", ideal = json("GET_INTEREST_SUMMARY", "Laxmi"), check = { it.has("Per day") && it.says("Laxmi") }),
        Case("Rahul se har mahine kitna byaaj milega", ideal = json("GET_INTEREST_SUMMARY", "Rahul"), check = { it.has("Per month") && it.says("Rahul") }),
        Case("Amit ka saalana byaaj kitna hai", ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.has("Per year") && it.says("Amit") }),
        Case("लक्ष्मी से हर महीने कितना ब्याज मिलेगा", ideal = json("GET_INTEREST_SUMMARY", "Laxmi"), check = { it.has("Per month") }, skip = setOf(Mode.INVENTED_NAME)),
        Case("राहुल से रोज़ का कितना ब्याज मिलता है", ideal = json("GET_INTEREST_SUMMARY", "Rahul"), check = { it.has("Per day") }, skip = setOf(Mode.INVENTED_NAME)),
        Case("हर हफ्ते कितना ब्याज मिल रहा है", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per week") }),
        // ---- follow-ups
        Case("per month how much I'm getting?", before = asked, ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per month") && it.says("Laxmi") }),
        Case("what about amit", before = asked, ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.has("Per day") && it.says("Amit") }),
        Case("and rahul?", before = asked, ideal = json("GET_INTEREST_SUMMARY", "Rahul"), check = { it.has("Per day") && it.says("Rahul") }),
        Case("aur amit ka?", before = asked, ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.has("Per day") && it.says("Amit") }),
        Case("what about per week from Amit", before = asked, ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.has("Per week") && it.says("Amit") }),
        Case("per year?", before = asked, ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per year") && it.says("Laxmi") }),
        // ---- balances
        Case("how much does Rahul owe me", ideal = json("GET_OUTSTANDING_BALANCE", "Rahul"), check = { it.says("Rahul") }),
        Case("Amit ka kitna baaki hai", ideal = json("GET_OUTSTANDING_BALANCE", "Amit"), check = { it.says("Amit") }),
        Case("Laxmi ka outstanding", ideal = json("GET_OUTSTANDING_BALANCE", "Laxmi"), check = { it.says("Laxmi") }),
        Case("राहुल पर कितना बकाया है", ideal = json("GET_OUTSTANDING_BALANCE", "Rahul"), check = { it.says("Rahul") || it.lines.isNotEmpty() }, skip = setOf(Mode.INVENTED_NAME)),
        Case("what is my total outstanding", ideal = json("GET_OUTSTANDING_BALANCE"), check = { it.lines.isNotEmpty() }),
        Case("kul kitna baaki hai sabka", ideal = json("GET_OUTSTANDING_BALANCE"), check = { it.lines.isNotEmpty() }),
        Case("who owes me the most", ideal = json("GET_OUTSTANDING_BALANCE", extra = ""","focus":"TOP_BORROWER""""), check = { it.says("Rahul") }),
        Case("sabse zyada kis pe baaki hai", ideal = json("GET_OUTSTANDING_BALANCE", extra = ""","focus":"TOP_BORROWER""""), check = { it.says("Rahul") }),
        // ---- other read-only
        Case("show my overdue loans", ideal = json("GET_OVERDUE_LOANS"), check = { it.says("Priya") || it.lines.any { l -> l.label.contains("Priya") } }),
        Case("meri overdue loans dikhao", ideal = json("GET_OVERDUE_LOANS"), check = { it.says("Priya") || it.lines.any { l -> l.label.contains("Priya") } }),
        Case("how much have I lent in total", ideal = json("GET_TOTAL_LENT"), check = { it.has("Total lent") }),
        Case("kul kitna diya hai maine", ideal = json("GET_TOTAL_LENT"), check = { it.has("Total lent") }),
        Case("repayment history of Amit", ideal = json("GET_REPAYMENT_HISTORY", "Amit"), check = { it.says("Amit") }),
        Case("when did I lend to Rahul", ideal = json("GET_LOAN_DETAILS", "Rahul"), check = { it.says("Rahul") || it.lines.isNotEmpty() }),
        Case("interest earned so far from Laxmi", ideal = json("GET_INTEREST_SUMMARY", "Laxmi"), check = { it.says("Laxmi") && !it.has("Per day") }),
        Case("byaaj kitna hua Amit ka", ideal = json("GET_INTEREST_SUMMARY", "Amit"), check = { it.says("Amit") && !it.has("Per day") }),
        Case("what is the interest rate on Rahul's loan", ideal = json("GET_LOAN_DETAILS", "Rahul"), check = { it.says("Rahul") || it.lines.any { l -> l.label.contains("rate", true) } }),
        // ---- typos, spoken style, mixed language
        Case("how much intrest i get from laxmi per day", ideal = json("GET_INTEREST_SUMMARY", "Laxmi"), check = { it.has("Per day") && it.says("Laxmi") }),
        Case("tell me rahul's balance", ideal = json("GET_OUTSTANDING_BALANCE", "Rahul"), check = { it.says("Rahul") }),
        Case("rahul kitna dega mujhe", ideal = json("GET_OUTSTANDING_BALANCE", "Rahul"), check = { it.says("Rahul") }),
        Case("kitna paisa bahar hai total", ideal = json("GET_OUTSTANDING_BALANCE"), check = { it.lines.isNotEmpty() }),
        Case("who is late with payment", ideal = json("GET_OVERDUE_LOANS"), check = { it.says("Priya") || it.lines.any { l -> l.label.contains("Priya") } }),
        Case("which loans are overdue", ideal = json("GET_OVERDUE_LOANS"), check = { it.says("Priya") || it.lines.any { l -> l.label.contains("Priya") } }),
        Case("priya ka loan kitna baaki hai", ideal = json("GET_OUTSTANDING_BALANCE", "Priya"), check = { it.says("Priya") }),
        Case("show me amit's loan details", ideal = json("GET_LOAN_DETAILS", "Amit"), check = { it.says("Amit") || it.lines.isNotEmpty() }),
        Case("amit ne kitna wapas kiya", ideal = json("GET_REPAYMENT_HISTORY", "Amit"), check = { it.says("Amit") }),
        Case("how many borrowers do i have", ideal = json("GET_BORROWER_DETAILS", extra = ""","focus":"ACTIVE_BORROWER_COUNT""""), check = { it.says("borrower") }),
        Case("monthly interest from rahul and amit together", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per month") && it.says("Rahul") && it.says("Amit") }),
        Case("meri total kamai byaaj se har mahine", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per month") }),
        Case("interest per day", ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per day") }),
        Case("rahul?", before = listOf(u to "how much does amit owe me", b to "Amit Roy owes you ₹2,000."), ideal = json("GET_OUTSTANDING_BALANCE", "Rahul"), check = { it.says("Rahul") }),
        Case("what about priya", before = listOf(u to "how much does amit owe me", b to "Amit Roy owes you ₹2,000."), ideal = json("GET_OUTSTANDING_BALANCE", "Priya"), check = { it.says("Priya") }),
        Case("what about all", before = asked, ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per day") && !it.says(" from ") }),
        Case("what about from all borrowers", before = asked + listOf(u to "what about all", b to "Your open loans earn about ₹25.00 per day."), ideal = json("GET_INTEREST_SUMMARY"), check = { it.has("Per day") && !it.says(" from ") }),
        Case("how much principal amount will I get from Laxmi", ideal = json("GET_OUTSTANDING_BALANCE", "Laxmi"), check = { it.says("Laxmi") }),
        Case("how much will I get in total from all lenders", ideal = json("GET_OUTSTANDING_BALANCE"), check = { !it.says(" from Laxmi") && it.lines.isNotEmpty() }),
        // ---- Phase 6: Hindi/Hinglish grammatical-role, direction, tense, ambiguity & action safety cases (14 cases -> 68 total)
        Case(
            phrase = "Sakshi ko 5000 diye 2% monthly open ended",
            ideal = json("CREATE_LOAN", "Sakshi", ""","principal":5000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is CreateLoanAction && it.principalPaise == 500_000L && it.loanType == LoanType.OPEN_ENDED } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "Sakshi ne mere se 2000 liye 2% monthly open ended",
            ideal = json("CREATE_LOAN", "Sakshi", ""","principal":2000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is CreateLoanAction && it.principalPaise == 200_000L && it.borrowerName == "Sakshi" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "मंथ्स ने मेरे से ₹2000 लिए 5% प्रति माह ओपन-एंडेड",
            ideal = json("CREATE_LOAN", "मंथ्स", ""","principal":2000,"interest_rate":5,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is CreateLoanAction && it.principalPaise == 200_000L } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.INVENTED_NAME, Mode.MALFORMED),
        ),
        Case(
            phrase = "Munch took 2000 rupees from me at 5% monthly due ek November 2027",
            ideal = json("CREATE_LOAN", "Munch", ""","principal":2000,"interest_rate":5,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2027-11-01""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is CreateLoanAction && it.principalPaise == 200_000L && it.maturityDate == "2027-11-01" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "Amit Roy ne 1000 wapas kiye today remaining balance",
            ideal = json("RECORD_REPAYMENT", "Amit Roy", ""","amount":1000,"date":"2027-03-01","interest_basis":"REMAINING_PRINCIPAL""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is RecordRepaymentAction && it.amountPaise == 100_000L && it.borrowerName == "Amit Roy" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "प्रिया ने ₹500 लौटा दिए आज बकाया पर",
            ideal = json("RECORD_REPAYMENT", "Priya Das", ""","amount":500,"date":"2027-03-01","interest_basis":"REMAINING_PRINCIPAL""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is RecordRepaymentAction && it.amountPaise == 50_000L && it.borrowerName == "Priya Das" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.INVENTED_NAME, Mode.MALFORMED),
        ),
        Case(
            phrase = "Amit Roy kal 1000 lauta dega",
            ideal = json("RECORD_REPAYMENT", "Amit Roy", ""","amount":1000"""),
            checkResult = { r -> r is EngineResult.Clarification && r.choices.any { it.interpretation.intent == IntentType.SIMULATE_REPAYMENT } },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "लक्ष्मी कल ₹500 लौटा देगी",
            ideal = json("RECORD_REPAYMENT", "Laxmi", ""","amount":500"""),
            checkResult = { r -> r is EngineResult.Clarification && r.choices.any { it.interpretation.intent == IntentType.SIMULATE_REPAYMENT } },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.INVENTED_NAME, Mode.MALFORMED),
        ),
        Case(
            phrase = "Agar Amit Roy 1000 wapas de de 15 March 2027 ko remaining balance par",
            ideal = json("SIMULATE_REPAYMENT", "Amit Roy", ""","amount":1000,"date":"2027-03-15","interest_basis":"REMAINING_PRINCIPAL""""),
            checkResult = { r -> (r as? EngineResult.Answer)?.says("Amit Roy") == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "Sakshi ko 5000 diye 18% byaaj par",
            ideal = json("CREATE_LOAN", "Sakshi", ""","principal":5000,"interest_rate":18"""),
            checkResult = { r -> r is EngineResult.Clarification && r.choices.isNotEmpty() },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
        Case(
            phrase = "Lakshmi ka kitna baaki hai",
            ideal = json("GET_OUTSTANDING_BALANCE", "Lakshmi"),
            checkResult = { r -> r is EngineResult.Clarification && r.question.contains("Did you mean Laxmi", ignoreCase = true) },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.INVENTED_NAME),
        ),
        Case(
            phrase = "Kitna byaaj mila?",
            ideal = json("GET_INTEREST_SUMMARY"),
            checkResult = { r -> (r as? EngineResult.Answer)?.lines?.isNotEmpty() == true },
            isGrammaticalOrSafetyCase = true,
        ),
        Case(
            phrase = "Amit Roy ka interest 3% monthly kar do",
            ideal = json("EDIT_LOAN", "Amit Roy", ""","interest_rate":3,"interest_period":"MONTHLY""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is EditLoanAction && it.newRate == "3" && it.borrowerName == "Amit Roy" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.WRONG_INTENT, Mode.MALFORMED, Mode.UNKNOWN),
        ),
        Case(
            phrase = "Maine Riya ko 20000 udhaar diye 18% monthly due ek November 2027",
            ideal = json("CREATE_LOAN", "Riya", ""","principal":20000,"interest_rate":18,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2027-11-01""""),
            checkResult = { r -> (r as? EngineResult.Proposal)?.action?.let { it is CreateLoanAction && it.principalPaise == 2_000_000L && it.maturityDate == "2027-11-01" } == true },
            isGrammaticalOrSafetyCase = true,
            skip = setOf(Mode.MALFORMED),
        ),
    )
}
