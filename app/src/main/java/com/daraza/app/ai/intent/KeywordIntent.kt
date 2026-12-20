package com.daraza.app.ai.intent

/**
 * A model-independent safety net for plain READ-ONLY questions. It is used only when the AI model fails to produce a usable
 * answer (broken JSON from a small local model, or "unknown"). It returns a query intent with no names filled in: the validator
 * then finds the borrower from the user's own words, exactly as it does for a model's answer.
 *
 * It never returns an intent that changes data, so a misreading can at worst answer the wrong question; it cannot save anything.
 */
object KeywordIntent {
    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val INTEREST = re("""\b(interest|byaaj|vyaj|earn\w*|income|getting|kamai|kama\w*)\b""")
    private val INTEREST_HINDI = listOf("ब्याज", "कमाई", "कमा", "आमदनी")
    private val TOP = re("""\b(who\s+owes\s+(me\s+)?(the\s+)?most|owes\s+(me\s+)?the\s+most|biggest\s+borrower|sabse\s+(zyada|jyada|jada))\b""")
    private val TOP_HINDI = listOf("सबसे ज़्यादा", "सबसे ज्यादा")
    private val OVERDUE = re("""\b(overdue|late|defaulter|atideya|due\s+date\s+(has\s+)?passed)\b""")
    private val OVERDUE_HINDI = listOf("अतिदेय", "देर से", "समय सीमा")
    private val TOTAL_LENT = re("""\b(total\s+lent|lent\s+in\s+total|how\s+much\s+(have\s+i|did\s+i)\s+lent?|kul\s+(diya|udhar)|kitna\s+(diya|udhar))\b""")
    private val TOTAL_LENT_HINDI = listOf("कुल दिया", "कुल उधार", "कितना दिया")
    private val HISTORY = re("""\b(repayment\s+history|payment\s+history|repaid|paid\s+back|payments?|bhugtan)\b""")
    private val HISTORY_HINDI = listOf("भुगतान", "चुकाया")
    private val OUTSTANDING = re("""\b(owe|owes|owed|outstanding|balance|pending|baaki|baki|bakaya|dena|due)\b""")
    private val OUTSTANDING_HINDI = listOf("बकाया", "बाकी", "देना", "कितना")

    fun interpret(text: String): Interpretation? {
        val t = text.trim()
        if (t.isEmpty()) return null
        fun any(r: Regex, h: List<String>) = r.containsMatchIn(t) || h.any { t.contains(it) }
        return when {
            any(TOP, TOP_HINDI) -> Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(focus = QueryFocus.TOP_BORROWER))
            any(OVERDUE, OVERDUE_HINDI) -> Interpretation(IntentType.GET_OVERDUE_LOANS)
            any(TOTAL_LENT, TOTAL_LENT_HINDI) -> Interpretation(IntentType.GET_TOTAL_LENT)
            any(INTEREST, INTEREST_HINDI) -> Interpretation(IntentType.GET_INTEREST_SUMMARY)
            any(HISTORY, HISTORY_HINDI) -> Interpretation(IntentType.GET_REPAYMENT_HISTORY)
            any(OUTSTANDING, OUTSTANDING_HINDI) -> Interpretation(IntentType.GET_OUTSTANDING_BALANCE)
            else -> null
        }
    }
}
