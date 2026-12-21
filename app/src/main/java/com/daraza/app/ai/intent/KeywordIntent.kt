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

    private val INTEREST = re("""\b(interest|intrest|interst|intarest|intreset|interet|intrst|byaaj|byaj|vyaj|biyaj|earn\w*|income|getting|kamai|kama\w*)\b""")
    private val INTEREST_HINDI = listOf("ब्याज", "कमाई", "कमा", "आमदनी")
    private val TOP = re("""\b(who\s+owes?\s+(?:me\s+)?(?:the\s+)?most|owes?\s+(?:me\s+)?the\s+most|biggest\s+borrower|sabse\s+(?:zyada|jyada|jada))\b""")
    private val TOP_HINDI = listOf("सबसे ज़्यादा", "सबसे ज्यादा")
    private val OVERDUE = re("""\b(overdue|late|defaulter|atideya|due\s+date\s+(?:has\s+)?passed|date\s+(?:pass|passed|finish|over))\b""")
    private val OVERDUE_HINDI = listOf("अतिदेय", "देर से", "समय सीमा")
    private val TOTAL_LENT = re("""\b(total\s+lent|lent\s+in\s+total|how\s+much\s+(?:have\s+i|did\s+i|i)\s+(?:lent?|give|gave)\s*(?:in\s+)?total|total\s+(?:i\s+)?(?:lent|give|gave)|kul\s+(?:diya|udhar)|kitna\s+(?:diya|udhar))\b""")
    private val TOTAL_LENT_HINDI = listOf("कुल दिया", "कुल उधार", "कितना दिया")
    private val LOAN_DETAILS = re("""\b(when\s+(?:did|do)\s+i\s+(?:lend|lent|give|gave)|when\s+(?:[a-z]+\s+)?(?:take|took|borrow|borrowed)\s+(?:a\s+)?loan|kab\s+(?:diya|diye|liya)|loan\s+details?|details?\s+of\s+.*loan|which\s+date\s+.*loan)\b""")
    private val LOAN_DETAILS_HINDI = listOf("कब दिया", "कब दिए", "कब लोन लिया", "कब कर्ज़ लिया", "कब लिया", "लोन की जानकारी", "कर्ज़ की जानकारी")
    private val MONTHLY_SUMMARY = re("""\b(monthly\s+summary|month'?s\s+summary|masik)\b""")
    private val MONTHLY_SUMMARY_HINDI = listOf("मासिक", "मासिक विवरण")
    private val BORROWER_COUNT = re("""\b(how\s+many\s+(?:borrowers?|people|person|customers?|clients?)|kitne\s+(?:borrowers?|log|logon|customers?))\b""")
    private val BORROWER_COUNT_HINDI = listOf("कितने उधारकर्ता", "कितने लोग")
    private val HISTORY = re("""\b(repayment\s+history|payment\s+history|repaid|paid\s+back|payments?|bhugtan|wapas|vapas|lautaya|returned)\b""")
    private val HISTORY_HINDI = listOf("भुगतान", "चुकाया")
    private val OUTSTANDING = re(
        """\b(owe|owes|owed|outstanding|balance|balnce|balanc|blnc|pending|amout|mony|principal(?:\s+amount)?|will\s+i\s+(?:get|receive)|(?:i\s+)?(?:get|take|receive)\s+from|how\s+much\s+(?:take|get)|(?:has|have|need(?:s)?)\s+to\s+pay|to\s+pay\s+me|baaki|baki|bakaya|dena|dega|degi|lena(?:\s+hai)?|milega|milna|due|bahar|outside)\b""",
    )
    private val OUTSTANDING_HINDI = listOf("बकाया", "बाकी", "देना", "कितना", "मूलधन", "मिलना है", "लेना है", "देना होगा", "देनी होगी", "देना पड़ेगा", "देनी पड़ेगी")

    private val FOLLOW_UP = re("""^(what about|how about|and|aur|or|then|uska|iska|unka|unki|uski)\b""")
    private val NAME_QUESTION = re("""^\S+(\s+\S+)?\s*\?$""")
    private val UNIT_WORD = re("""\b(per\s*(day|week|month|year)|daily|weekly|monthly|yearly|roz|rozana|har\s*(din|hafte|mahine|saal))\b""")
    private val UNIT_HINDI = listOf("प्रति दिन", "हर दिन", "रोज", "हर हफ्ते", "हर महीने", "हर साल", "प्रति माह", "सालाना")
    private val WHAT_IF = re("""\b(what\s*if|if|suppose|agar|partial)\b""")
    private val WHAT_IF_HINDI = listOf("अगर", "क्या होगा", "मान लो", "यदि")

    /**
     * True when the user's own words ask a hypothetical or name an amount: the only things that make a "what-if repayment"
     * a believable reading. A model that says SIMULATE_REPAYMENT for a plain question is wrong.
     */
    fun mentionsWhatIfOrAmount(text: String): Boolean =
        text.any { it.isDigit() } || WHAT_IF.containsMatchIn(text) || WHAT_IF_HINDI.any { text.contains(it) } ||
            re("""\b(hazaar|hajar|thousand|lakh|lac|sau|hundred)\b""").containsMatchIn(text) || listOf("हज़ार", "हजार", "लाख", "सौ").any { text.contains(it) }

    private val ACTION_VERB = re("""\b(add|create|new\s+(loan|borrower)|edit|change|update|set|record|register|jodo|jodna|badlo|badal|kar\s*do|kardo|banao)\b""")
    private val ACTION_HINDI = listOf("जोड़ो", "जोड़ें", "बदलो", "बदल दो", "कर दो", "बनाओ", "दर्ज")
    private val QUESTION_STARTER = re("""^(?:how|what|when|who|which|where|kitna|kitne|kitni|kab|kaun|kya)\b|\?$""")

    fun looksLikeQuestion(text: String): Boolean = QUESTION_STARTER.containsMatchIn(text.trim())

    /**
     * True when the user's own words ask for an action: an amount, a what-if, or an action verb. A plain question
     * ("how much interest per day from Laxmi") has none of these, so a model's ADD_BORROWER / CREATE_LOAN for it is wrong.
     */
    fun looksLikeAction(text: String): Boolean =
        mentionsWhatIfOrAmount(text) || ACTION_VERB.containsMatchIn(text) || ACTION_HINDI.any { text.contains(it) }

    /**
     * Understands [text]; a short follow-up ("what about Amit", "what about all borrowers", "per year?") inherits the topic
     * from [priorText] or earlier turns in [priorConversation].
     */
    fun interpret(text: String, priorText: String, priorConversation: List<String> = emptyList()): Interpretation? {
        interpret(text)?.let { return it }
        val t = text.trim()
        if (t.isEmpty() || t.split(Regex("\\s+")).size > 7) return null
        val hasPrior = priorText.isNotBlank() || priorConversation.any { it.isNotBlank() }
        if (!hasPrior) return null
        // "Rahul?" or "what about all borrowers?" right after a question: same question with updated scope.
        val followUp = FOLLOW_UP.containsMatchIn(t) || UNIT_WORD.containsMatchIn(t) || UNIT_HINDI.any { t.contains(it) } || NAME_QUESTION.containsMatchIn(t)
        if (!followUp) return null
        return interpret(priorText) ?: priorConversation.firstNotNullOfOrNull { turn -> interpret(turn) }
    }

    private val DEFINITIONAL_QUESTION = re(
        """^(?:what\s+(?:is|are|does|do)\s+(?!i\b|my\b|we\b|our\b|they\b|he\b|she\b|the\s+(?:total|interest|balance|amount|due|pending|overdue|loan))|what'?s\s+(?:simple|compound)\b|difference\s+between\b|explain\b|define\b|how\s+(?:does|is)\s+(?:simple|compound)\s+interest)""",
    )
    private val PERSONAL_LEDGER_CUE = re("""\b(my|me|i|owe|owes|owed|borrower|ledger|loan\s+\w+|from\s+[A-Za-z]|to\s+[A-Za-z])\b""")
    private val HINDI_DEFINITIONAL = listOf("क्या है", "किसे कहते", "मतलब क्या", "अंतर क्या", "क्या अंतर", "अंतर है", "फ़र्क", "फर्क", "समझाओ")
    private val HINDI_PERSONAL_CUE = listOf("मेरा", "मेरे", "मेरी", "मुझे", "कुल", "बाकी", "बकाया")

    private val CONCEPTUAL_FINANCE_QUESTION = re(
        """\b(?:difference\s+between\b.*\b(?:simple|compound|interest|flat|reducing)|(?:what(?:'?s|\s+is|\s+are)|explain|define|meaning\s+of|how\s+(?:does|do|is))\s+(?:the\s+)?(?:difference\s+between\s+)?(?:simple|compound)(?:\s+(?:and|or|vs)\s+(?:simple|compound))?\s+interest|simple\s+(?:vs|or)\s+compound)\b""",
    )
    private val CONCEPT_LEDGER_EXCLUSION = re("""\b(?:total|lent|balance|pending|overdue|summary|repaid|paid|history|earnings?|borrower|borrowers)\b""")
    private val HINDI_CONCEPT_EXCLUSION = listOf("ब्याज दर", "उधारकर्ता", "भुगतान", "कर्ज़दार", "बकाया", "कुल दिया")

    /**
     * True only for unambiguous conceptual/educational finance questions (never borrower/portfolio ledger queries).
     * Used by AssistantEngine to stop small local models from dumping portfolio balances on "simple vs compound" questions.
     */
    fun isConceptualQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (PERSONAL_LEDGER_CUE.containsMatchIn(t) || t.any { it.isDigit() }) return false
        if (t.contains("'s", ignoreCase = true) || t.contains("\u2019s", ignoreCase = true)) return false
        if (t.contains("partial", ignoreCase = true) && t.contains("remaining", ignoreCase = true) && t.contains("full", ignoreCase = true)) {
            return true
        }
        if (CONCEPT_LEDGER_EXCLUSION.containsMatchIn(t)) return false
        return CONCEPTUAL_FINANCE_QUESTION.containsMatchIn(t) ||
            (HINDI_DEFINITIONAL.any { t.contains(it) } && HINDI_PERSONAL_CUE.none { t.contains(it) } && HINDI_CONCEPT_EXCLUSION.none { t.contains(it) })
    }

    fun isDefinitionalQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (isConceptualQuestion(t)) return true
        if (DEFINITIONAL_QUESTION.containsMatchIn(t) && !PERSONAL_LEDGER_CUE.containsMatchIn(t)) return true
        return HINDI_DEFINITIONAL.any { t.contains(it) } && HINDI_PERSONAL_CUE.none { t.contains(it) }
    }

    fun interpret(text: String): Interpretation? {
        val t = text.trim()
        if (t.isEmpty() || isDefinitionalQuestion(t)) return null
        fun any(r: Regex, h: List<String>) = r.containsMatchIn(t) || h.any { t.contains(it) }
        return when {
            any(TOP, TOP_HINDI) -> Interpretation(IntentType.GET_OUTSTANDING_BALANCE, Entities(focus = QueryFocus.TOP_BORROWER))
            any(OVERDUE, OVERDUE_HINDI) -> Interpretation(IntentType.GET_OVERDUE_LOANS)
            any(BORROWER_COUNT, BORROWER_COUNT_HINDI) -> Interpretation(IntentType.GET_BORROWER_DETAILS, Entities(focus = QueryFocus.ACTIVE_BORROWER_COUNT))
            any(TOTAL_LENT, TOTAL_LENT_HINDI) -> Interpretation(IntentType.GET_TOTAL_LENT)
            any(LOAN_DETAILS, LOAN_DETAILS_HINDI) -> Interpretation(IntentType.GET_LOAN_DETAILS)
            any(MONTHLY_SUMMARY, MONTHLY_SUMMARY_HINDI) -> Interpretation(IntentType.GET_MONTHLY_SUMMARY)
            any(INTEREST, INTEREST_HINDI) -> Interpretation(IntentType.GET_INTEREST_SUMMARY)
            any(HISTORY, HISTORY_HINDI) -> Interpretation(IntentType.GET_REPAYMENT_HISTORY)
            any(OUTSTANDING, OUTSTANDING_HINDI) -> Interpretation(IntentType.GET_OUTSTANDING_BALANCE)
            else -> null
        }
    }
}
