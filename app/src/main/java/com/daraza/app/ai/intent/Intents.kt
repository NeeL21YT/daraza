package com.daraza.app.ai.intent

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Everything the assistant can be asked to do. Gemini proposes one; Daraza decides what actually happens. Unknown wire values map to [UNKNOWN_INTENT]. */
enum class IntentType {
    ADD_BORROWER, CREATE_LOAN, EDIT_LOAN, RECORD_REPAYMENT, SIMULATE_REPAYMENT,
    GET_BORROWER_DETAILS, GET_LOAN_DETAILS, GET_OUTSTANDING_BALANCE, GET_INTEREST_SUMMARY, GET_OVERDUE_LOANS,
    GET_TOTAL_LENT, GET_REPAYMENT_HISTORY, GET_MONTHLY_SUMMARY, EXPLAIN_INTEREST,
    GENERAL_QUESTION, CLARIFICATION_REQUIRED, UNKNOWN_INTENT;

    val changesData: Boolean get() = this == ADD_BORROWER || this == CREATE_LOAN || this == EDIT_LOAN || this == RECORD_REPAYMENT
    val isQuery: Boolean get() = this in setOf(
        SIMULATE_REPAYMENT,
        GET_BORROWER_DETAILS, GET_LOAN_DETAILS, GET_OUTSTANDING_BALANCE, GET_INTEREST_SUMMARY, GET_OVERDUE_LOANS,
        GET_TOTAL_LENT, GET_REPAYMENT_HISTORY, GET_MONTHLY_SUMMARY, EXPLAIN_INTEREST,
    )

    companion object {
        fun fromWire(value: String?): IntentType {
            val key = value?.trim()?.uppercase()?.replace(Regex("[^A-Z]+"), "_")?.trim('_') ?: return UNKNOWN_INTENT
            return entries.firstOrNull { it.name == key } ?: UNKNOWN_INTENT
        }
    }
}

enum class TimePeriod { TODAY, THIS_MONTH, LAST_MONTH, THIS_YEAR, ALL_TIME }

/** Special-case questions that have no named borrower. */
enum class QueryFocus { TOP_BORROWER, ACTIVE_BORROWER_COUNT }

/**
 * What Gemini extracted, after validation of every field's TYPE. Amounts are whole paise and dates are ISO strings,
 * so the whole structure can be stored and replayed. A field whose value was unusable is listed in [invalidFields]
 * instead of being guessed. Nothing here is trusted yet: [IntentValidator] checks it against the real ledger.
 */
@Serializable
data class Entities(
    val borrowerName: String? = null,
    val phoneNumber: String? = null,
    val principalPaise: Long? = null,
    val amountPaise: Long? = null,
    /** Percent, as a plain decimal string ("2", "1.5"). */
    val rate: String? = null,
    val ratePeriod: InterestRatePeriod? = null,
    val customPeriodDays: Int? = null,
    val interestType: InterestCalculationType? = null,
    val compounding: CompoundingFrequency? = null,
    val loanType: LoanType? = null,
    val date: String? = null,
    val maturityDate: String? = null,
    /** Optional future projection date in a two-date what-if repayment query (e.g. pay today, project interest by March 17). */
    val projectionDate: String? = null,
    val timePeriod: TimePeriod? = null,
    /** yyyy-MM */
    val month: String? = null,
    val focus: QueryFocus? = null,
    val interestBasis: InterestPrincipalBasis? = null,
    val invalidFields: List<String> = emptyList(),
)

@Serializable
data class Interpretation(
    val intent: IntentType,
    val entities: Entities = Entities(),
    /** Gemini's own opinion. Daraza re-derives what is really missing and never relies on this list. */
    val missingFields: List<String> = emptyList(),
    val clarificationQuestion: String? = null,
    /** Free text for GENERAL_QUESTION / UNKNOWN_INTENT. */
    val reply: String? = null,
    /** Set when the user picked a borrower or loan from a list: resolution is then local, with no model call. */
    val resolvedBorrowerId: String? = null,
    val resolvedLoanId: String? = null,
)

sealed interface ParseOutcome {
    data class Parsed(val interpretation: Interpretation) : ParseOutcome
    data class Malformed(val reason: String) : ParseOutcome
}

/** Turns the model's JSON text into an [Interpretation], rejecting anything that is not the agreed shape. */
object IntentParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String): ParseOutcome {
        val text = extractJsonObject(raw) ?: return ParseOutcome.Malformed("no JSON object")
        val root = try { json.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null }
            ?: return ParseOutcome.Malformed("not valid JSON")
        val intentWire = (root["intent"] as? JsonPrimitive)?.contentOrNull ?: return ParseOutcome.Malformed("missing intent")
        val intent = IntentType.fromWire(intentWire)
        val e = (root["entities"] as? JsonObject) ?: root
        val invalid = ArrayList<String>()

        fun prim(key: String): JsonPrimitive? = (e[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.contentOrNull?.isNotBlank() == true }
        fun text(key: String, max: Int = 200): String? = prim(key)?.content?.trim()?.take(max)
        fun money(key: String): Long? {
            val p = prim(key) ?: return null
            val cleaned = p.content.replace(Regex("[₹,\\s]|rs\\.?|inr", RegexOption.IGNORE_CASE), "")
            return when (val m = Money.parseRupees(cleaned)) {
                is DomainResult.Success -> m.value.paise.also { if (it < 0) { invalid += key; return null } }
                is DomainResult.Failure -> { invalid += key; null }
            }
        }
        fun date(key: String): String? {
            val p = prim(key) ?: return null
            return try { LocalDate.parse(p.content.trim()).toString() } catch (_: Exception) { invalid += key; null }
        }
        fun <T : Enum<T>> enumOf(key: String, parse: (String) -> T?): T? {
            val p = prim(key) ?: return null
            return parse(p.content.trim().uppercase().replace(Regex("[^A-Z]+"), "_").trim('_')) ?: run { invalid += key; null }
        }

        val rate = prim("interest_rate")?.let { p ->
            try { BigDecimal(p.content.replace("%", "").trim()).takeIf { it.signum() >= 0 }?.stripTrailingZeros()?.toPlainString() } catch (_: Exception) { null }
                ?: run { invalid += "interest_rate"; null }
        }
        val currency = text("currency", 8)?.uppercase()
        if (currency != null && currency != "INR" && currency != "RS" && currency != "₹") invalid += "currency"
        val customDays = prim("custom_period_days")?.content?.trim()?.toIntOrNull().also { if (prim("custom_period_days") != null && it == null) invalid += "custom_period_days" }
        val month = text("month", 7)?.takeIf { Regex("\\d{4}-(0[1-9]|1[0-2])").matches(it) }.also { if (prim("month") != null && it == null) invalid += "month" }

        val entities = Entities(
            borrowerName = text("borrower_name", 120),
            phoneNumber = text("phone_number", 24),
            principalPaise = money("principal"),
            amountPaise = money("amount"),
            rate = rate,
            ratePeriod = enumOf("interest_period", ::periodOf),
            customPeriodDays = customDays,
            interestType = enumOf("interest_type") { s -> if (s.startsWith("COMPOUND")) InterestCalculationType.COMPOUND else if (s.startsWith("SIMPLE")) InterestCalculationType.SIMPLE else null },
            compounding = enumOf("compounding") { s -> CompoundingFrequency.entries.firstOrNull { it.name == s } ?: if (s == "ANNUALLY") CompoundingFrequency.YEARLY else null },
            loanType = enumOf("loan_type") { s ->
                when {
                    s.contains("FIXED") -> LoanType.FIXED_TERM
                    s.contains("OPEN") -> LoanType.OPEN_ENDED
                    else -> null
                }
            },
            date = date("date"),
            maturityDate = date("maturity_date"),
            timePeriod = enumOf("time_period") { s -> TimePeriod.entries.firstOrNull { it.name == s } },
            month = month,
            focus = enumOf("focus") { s -> QueryFocus.entries.firstOrNull { it.name == s } },
            invalidFields = invalid.distinct(),
        )
        val missing = (root["missing_fields"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.take(40) }.orEmpty().take(10)
        return ParseOutcome.Parsed(
            Interpretation(
                intent = intent,
                entities = entities,
                missingFields = missing,
                clarificationQuestion = (root["clarification_question"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(400)?.takeIf { it.isNotEmpty() },
                reply = (root["reply"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    /** Models sometimes wrap JSON in markdown fences or add a sentence around it. */
    fun extractJsonObject(raw: String): String? {
        val candidates = ArrayList<String>()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '{') {
                val end = findMatchingBrace(raw, i)
                if (end > i) {
                    candidates += raw.substring(i, end + 1)
                    i = end + 1
                    continue
                }
            }
            i++
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { candidate ->
            val obj = runCatching { json.parseToJsonElement(candidate) as? JsonObject }.getOrNull()
            obj != null && obj.containsKey("intent")
        } ?: candidates.first()
    }

    private fun findMatchingBrace(raw: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val ch = raw[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return -1
    }

    fun periodOf(s: String): InterestRatePeriod? = when (s) {
        "DAILY", "DAY", "PER_DAY", "DAYS" -> InterestRatePeriod.DAILY
        "WEEKLY", "WEEK", "PER_WEEK" -> InterestRatePeriod.WEEKLY
        "MONTHLY", "MONTH", "PER_MONTH", "MONTHS" -> InterestRatePeriod.MONTHLY
        "QUARTERLY", "QUARTER", "PER_QUARTER" -> InterestRatePeriod.QUARTERLY
        "HALF_YEARLY", "HALF_YEAR", "SEMI_ANNUAL", "SEMIANNUAL", "SIX_MONTHLY" -> InterestRatePeriod.HALF_YEARLY
        "YEARLY", "YEAR", "ANNUAL", "ANNUALLY", "PER_YEAR", "PER_ANNUM", "PA", "ANNUM" -> InterestRatePeriod.YEARLY
        "CUSTOM" -> InterestRatePeriod.CUSTOM
        else -> null
    }

}
