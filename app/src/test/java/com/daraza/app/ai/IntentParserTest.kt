package com.daraza.app.ai

import com.daraza.app.ai.action.NameMatcher
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.intent.QueryFocus
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.domain.model.InterestRatePeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentParserTest {
    private fun parse(s: String): Interpretation = (IntentParser.parse(s) as ParseOutcome.Parsed).interpretation
    private fun malformed(s: String) = assertTrue(s, IntentParser.parse(s) is ParseOutcome.Malformed)

    @Test fun `the spec example parses into typed entities`() {
        val i = parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul","principal":5000,"currency":"INR","interest_rate":2,"interest_period":"MONTHLY"},"missing_fields":[],"requires_confirmation":true}""")
        assertEquals(IntentType.CREATE_LOAN, i.intent)
        assertEquals("Rahul", i.entities.borrowerName)
        assertEquals(500_000L, i.entities.principalPaise)
        assertEquals("2", i.entities.rate)
        assertEquals(InterestRatePeriod.MONTHLY, i.entities.ratePeriod)
        assertTrue(i.entities.invalidFields.isEmpty())
    }

    @Test fun `markdown fences and surrounding prose are tolerated`() {
        assertEquals(IntentType.GET_TOTAL_LENT, parse("Sure!\n```json\n{\"intent\":\"GET_TOTAL_LENT\"}\n```").intent)
    }

    @Test fun `amounts accept numbers and rupee strings but never more than two decimals`() {
        assertEquals(250_050L, parse("""{"intent":"RECORD_REPAYMENT","entities":{"amount":2500.50}}""").entities.amountPaise)
        assertEquals(500_000L, parse("""{"intent":"RECORD_REPAYMENT","entities":{"amount":"₹5,000"}}""").entities.amountPaise)
        assertEquals(1_200_000L, parse("""{"intent":"RECORD_REPAYMENT","entities":{"amount":"Rs. 12,000"}}""").entities.amountPaise)
        val bad = parse("""{"intent":"RECORD_REPAYMENT","entities":{"amount":5000.555}}""")
        assertNull(bad.entities.amountPaise); assertTrue("amount" in bad.entities.invalidFields)
        val words = parse("""{"intent":"CREATE_LOAN","entities":{"principal":"a lot"}}""")
        assertNull(words.entities.principalPaise); assertTrue("principal" in words.entities.invalidFields)
        assertTrue("amount" in parse("""{"intent":"RECORD_REPAYMENT","entities":{"amount":-5}}""").entities.invalidFields)
    }

    @Test fun `negative amounts and rates are marked invalid`() {
        val e = parse("""{"intent":"CREATE_LOAN","entities":{"principal":-100,"interest_rate":-2}}""").entities
        assertNull(e.principalPaise); assertNull(e.rate)
        assertTrue("principal" in e.invalidFields && "interest_rate" in e.invalidFields)
    }

    @Test fun `unknown intents become UNKNOWN_INTENT and missing or broken documents are malformed`() {
        assertEquals(IntentType.UNKNOWN_INTENT, parse("""{"intent":"FLY_TO_THE_MOON"}""").intent)
        assertEquals(IntentType.GET_OVERDUE_LOANS, parse("""{"intent":"get overdue loans"}""").intent)
        malformed("""{"entities":{}}"""); malformed("not json at all"); malformed("[1,2,3]"); malformed(""); malformed("""{"intent":""")
    }

    @Test fun `dates periods currency and enums are validated`() {
        val e = parse("""{"intent":"CREATE_LOAN","entities":{"date":"yesterday","maturity_date":"2027-06-30","loan_type":"FIXED_TERM","interest_period":"fortnightly","currency":"USD","time_period":"LAST_MONTH","month":"2027-13"}}""").entities
        assertNull(e.date); assertEquals("2027-06-30", e.maturityDate); assertNull(e.ratePeriod)
        assertEquals(com.daraza.app.domain.model.LoanType.FIXED_TERM, e.loanType)
        assertEquals(TimePeriod.LAST_MONTH, e.timePeriod); assertNull(e.month)
        assertTrue(listOf("date", "interest_period", "currency", "month").all { it in e.invalidFields })
    }

    @Test fun `period synonyms`() {
        for ((wire, period) in mapOf("per month" to InterestRatePeriod.MONTHLY, "annual" to InterestRatePeriod.YEARLY, "Weekly" to InterestRatePeriod.WEEKLY, "per_annum" to InterestRatePeriod.YEARLY, "half-yearly" to InterestRatePeriod.HALF_YEARLY, "DAY" to InterestRatePeriod.DAILY)) {
            assertEquals(wire, period, parse("""{"intent":"CREATE_LOAN","entities":{"interest_period":"$wire"}}""").entities.ratePeriod)
        }
    }

    @Test fun `focus and clarification`() {
        val i = parse("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"focus":"TOP_BORROWER"}}""")
        assertEquals(QueryFocus.TOP_BORROWER, i.entities.focus)
        val c = parse("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Rahul"},"missing_fields":["principal"],"clarification_question":"How much money would you like to lend Rahul?"}""")
        assertEquals(listOf("principal"), c.missingFields); assertEquals("How much money would you like to lend Rahul?", c.clarificationQuestion)
    }

    @Test fun `every wire intent in the spec exists`() {
        for (n in listOf("ADD_BORROWER", "CREATE_LOAN", "RECORD_REPAYMENT", "SIMULATE_REPAYMENT", "GET_BORROWER_DETAILS", "GET_LOAN_DETAILS", "GET_OUTSTANDING_BALANCE", "GET_INTEREST_SUMMARY", "GET_OVERDUE_LOANS", "GET_TOTAL_LENT", "GET_REPAYMENT_HISTORY", "GET_MONTHLY_SUMMARY", "EXPLAIN_INTEREST", "GENERAL_QUESTION", "CLARIFICATION_REQUIRED", "UNKNOWN_INTENT")) {
            assertEquals(n, IntentType.fromWire(n).name)
        }
        assertTrue(IntentType.CREATE_LOAN.changesData); assertFalse(IntentType.GET_TOTAL_LENT.changesData); assertTrue(IntentType.GET_TOTAL_LENT.isQuery)
        assertFalse(IntentType.SIMULATE_REPAYMENT.changesData); assertTrue(IntentType.SIMULATE_REPAYMENT.isQuery)
    }

    @Test fun `oversized free text is truncated`() {
        val i = parse("""{"intent":"GENERAL_QUESTION","reply":"${"x".repeat(5000)}"}""")
        assertEquals(2000, i.reply!!.length)
    }

    // ------------------------------------------------------------------ names

    private val people = listOf("1" to "Rahul Sharma", "2" to "Rahul Verma", "3" to "Priya Das", "4" to "Mohammed Rafiq")

    @Test fun `exact partial and fuzzy matching`() {
        assertEquals(NameMatcher.Quality.EXACT, NameMatcher.find("priya das", people).quality)
        NameMatcher.find("Rahul", people).also { assertEquals(NameMatcher.Quality.PARTIAL, it.quality); assertEquals(listOf("1", "2"), it.ids) }
        assertEquals(listOf("2"), NameMatcher.find("Rahul V", people).ids)
        assertEquals(listOf("3"), NameMatcher.find("Priya", people).ids)
        NameMatcher.find("Priyaa", people).also { assertEquals(NameMatcher.Quality.FUZZY, it.quality); assertEquals(listOf("3"), it.ids) }
        NameMatcher.find("Lakshmi", people + listOf("5" to "Laxmi")).also {
            assertEquals(NameMatcher.Quality.FUZZY, it.quality)
            assertEquals(listOf("5"), it.ids)
        }
        val indianNames = people + listOf(
            "5" to "Laxmi",
            "6" to "Shubham",
            "7" to "Karthik",
            "8" to "Saurabh",
            "9" to "Gaurav",
            "10" to "Abhishek",
            "11" to "Sanjay",
            "12" to "Meera",
            "13" to "Puja",
            "14" to "Riya",
            "15" to "Deepak",
            "16" to "Vikas",
            "17" to "Siddharth",
            "18" to "Rizwan",
            "19" to "Geeta",
        )
        for ((spoken, expectedId) in listOf(
            "Lakshmi" to "5",
            "Subham" to "6",
            "Kartik" to "7",
            "Cartic" to "7",
            "Karthick" to "7",
            "Sorab" to "8",
            "Sourav" to "8",
            "Gorav" to "9",
            "Gourav" to "9",
            "Abisek" to "10",
            "Sanjai" to "11",
            "Mira" to "12",
            "Pooja" to "13",
            "Ria" to "14",
            "Dipak" to "15",
            "Vikash" to "16",
            "Sidharth" to "17",
            "Rijwan" to "18",
            "Gita" to "19",
        )) {
            NameMatcher.find(spoken, indianNames).also {
                assertEquals("Expected FUZZY for $spoken", NameMatcher.Quality.FUZZY, it.quality)
                assertEquals("Expected $expectedId for $spoken", listOf(expectedId), it.ids)
            }
        }
        // Reverse direction: spoken "Puja" when ledger has "Pooja"
        NameMatcher.find("Puja", listOf("20" to "Pooja")).also {
            assertEquals(NameMatcher.Quality.FUZZY, it.quality)
            assertEquals(listOf("20"), it.ids)
        }
        // Speech N-best alternative selection: prefers exact active borrower spelling when phonetically matching primary
        assertEquals(
            "Laxmi se kitna interest milega",
            NameMatcher.pickSpeechAlternative(
                "Lakshmi se kitna byaj milega",
                listOf("Laxmi se kitna interest milega"),
                listOf("Rahul Sharma", "Laxmi"),
            ),
        )
        assertEquals(
            "Sita se 500 liye",
            NameMatcher.pickSpeechAlternative(
                "Sita se 500 liye",
                listOf("Gita se 500 liye"),
                listOf("Gita"),
            ),
        )
        assertEquals(
            "Pooja ko 5000 diye",
            NameMatcher.pickSpeechAlternative(
                "Pooja ko 5000 diye",
                listOf("Puja ko 5000 diye"),
                listOf("Pooja", "Puja"),
            ),
        )
        assertEquals(NameMatcher.Quality.NONE, NameMatcher.find("Zubin", people).quality)
        assertEquals(NameMatcher.Quality.NONE, NameMatcher.find("   ", people).quality)
    }

    @Test fun `punctuation case and spacing are ignored`() {
        assertEquals("rahul sharma", NameMatcher.normalize("  Rahul   SHARMA. "))
        assertEquals(listOf("1"), NameMatcher.find("rahul-sharma", people).ids)
    }

    @Test fun `short names are never fuzzy matched`() {
        assertEquals(NameMatcher.Quality.NONE, NameMatcher.find("Ram", listOf("1" to "Rao")).quality)
    }

    @Test fun `levenshtein`() {
        assertEquals(0, NameMatcher.distance("abc", "abc")); assertEquals(1, NameMatcher.distance("abc", "abd")); assertEquals(3, NameMatcher.distance("", "abc"))
    }

    @Test fun `hindi devanagari names match english ledger borrowers across scripts`() {
        val mixed = people + listOf("5" to "Laxmi", "6" to "Amit", "7" to "Sandeep", "8" to "Deepak")
        assertEquals("राहुल", NameMatcher.normalize("राहुल"))
        NameMatcher.find("राहुल", mixed).also {
            assertEquals(NameMatcher.Quality.PARTIAL, it.quality)
            assertEquals(listOf("1", "2"), it.ids)
            assertEquals(true, it.crossScript)
        }
        NameMatcher.find("राहुल शर्मा", mixed).also {
            assertEquals(NameMatcher.Quality.EXACT, it.quality)
            assertEquals(listOf("1"), it.ids)
            assertEquals(true, it.crossScript)
        }
        NameMatcher.find("प्रिया", mixed).also { assertEquals(listOf("3"), it.ids) }
        NameMatcher.find("लक्ष्मी", mixed).also { assertEquals(listOf("5"), it.ids) }
        NameMatcher.find("अमित", mixed).also { assertEquals(listOf("6"), it.ids) }
        NameMatcher.find("संदीप", mixed).also { assertEquals(listOf("7"), it.ids) }
        NameMatcher.find("दीपक", mixed).also { assertEquals(listOf("8"), it.ids) }
        // Reverse direction: Devanagari borrower matched by English query
        assertEquals(listOf("h1"), NameMatcher.find("Rahul", listOf("h1" to "राहुल")).ids)
    }
}
