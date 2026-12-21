package com.daraza.app.ai.intent

import com.daraza.app.ai.action.ContextManager

/** Who transferred money relative to the lender (speaker) based on syntax and postpositions. */
enum class MoneyDirection {
    SPEAKER_TO_PERSON,
    PERSON_TO_SPEAKER,
    UNKNOWN,
}

/** Grammatical tense / modality of a financial utterance. */
enum class UtteranceTense {
    COMPLETED,
    FUTURE_PROMISE,
    HYPOTHETICAL,
    QUERY,
    EDIT_OR_REQUEST,
    UNKNOWN,
}

/**
 * Structured grammatical-role, direction, and tense snapshot derived deterministically from raw text.
 * Compensates for small local models confusing Hindi postpositions (`ko`, `ne`, `mere se`) and future vs completed tense.
 */
data class GrammaticalRoleAnalysis(
    val direction: MoneyDirection,
    val tense: UtteranceTense,
    val postpositionEvidence: List<String>,
    val isCreateLoanStatement: Boolean,
    val isExplicitRepaymentStatement: Boolean,
    val isHypotheticalRepayment: Boolean,
    val isFutureRepaymentPromise: Boolean,
    val isInterestQuery: Boolean,
    val isBalanceQuery: Boolean,
    val isLoanDetailsQuery: Boolean,
    val isRepaymentHistoryQuery: Boolean,
    val isPortfolioQuery: Boolean,
    val isExplicitMonthSummary: Boolean,
    val isNonInterestSwitch: Boolean,
    val isEditRequest: Boolean,
    val hasNewLoanCue: Boolean,
    val hasAllLoansCue: Boolean,
    val hasPersonPronoun: Boolean,
    val isQuestionOrInterrogative: Boolean,
    val referencesThisLoan: Boolean,
    val hasFollowUpPrefix: Boolean,
)

/**
 * Deterministic Hindi, Hinglish, and English syntactic/grammatical analyzer.
 * Keeps postposition role analysis (`ko` vs `ne` vs `mere se`) and tense detection pure and side-effect free.
 */
object GrammaticalRoleAnalyzer {
    val EDIT_CUE = Regex(
        """\b(edit|update|change|modify|correct|revise|adjust|instead|kar do|kardo|kar de|karde|badlo|badal do)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EDIT_HINDI_CUE = Regex(
        """(?<![\p{L}\p{M}])(?:कर\s*दो|करदो|कर\s*दे(?!गी|गा|ंगे)|करदे(?!गी|गा|ंगे)|बदलो|बदल\s*दो|सुधार|चेंज|अपडेट|एडिट)(?![\p{L}\p{M}])""",
    )

    private val NEW_LOAN_CUE = Regex(
        """\b(new loan|another loan|second loan|add loan|create loan|naya loan|nava loan|dusra loan|doosra loan)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NEW_LOAN_HINDI = listOf("नया लोन", "नई लोन", "नया कर्ज़", "नया कर्ज", "दूसरा लोन", "दूसरा कर्ज़", "और एक लोन", "और एक कर्ज़")

    private val PORTFOLIO_QUERY_CUE = Regex(
        """\b(in\s+total|total\s+of|total\s+money|all\s+loans|all\s+borrowers|all\s+lenders|all\s+people|from\s+all|of\s+all|for\s+all|what\s+about\s+all|how\s+about\s+all|both\s+loans|both\s+borrowers|both\s+lenders|everyone|everybody|overall|altogether|combined|will\s+i\s+earn|will\s+i\s+get|i\s+earn|i\s+get|sabka|sabhi|dono\s+loan|kul|kitna\s+milega)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PORTFOLIO_QUERY_HINDI = listOf("सबका", "सभी का", "सभी उधारकर्ता", "दोनों लोन", "दोनों कर्ज़", "कुल", "सभी लोन", "सभी कर्ज़", "सभी")

    private val LOAN_DETAILS_CUE = Regex(
        """\b(when\s+(?:did|was|were)|which date|what date|loan date|lending date|took\s+(?:a\s+|the\s+)?loans?|take\s+(?:a\s+|the\s+)?loans?|taken\s+(?:a\s+|the\s+)?loans?|kab\s+loan|loan\s+kab|kab\s+diya|kab\s+liya|kab\s+liye|kab\s+udhaar|udhaar\s+kab|tarikh|tareekh|loan details)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LOAN_DETAILS_HINDI = listOf("कब लोन", "लोन कब", "कब कर्ज़", "कर्ज़ कब", "कब कर्ज", "कब दिया", "कब लिया", "कब उधार", "तारीख")

    private val REPAYMENT_HISTORY_CUE = Regex(
        """\b(repayment history|paid back|repaid|repayments?\b|wapas\s+kiya|wapas\s+kiye|kitna\s+chukaya|kitna\s+wapas|ne\s+kitna\s+(wapas|vapas))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REPAYMENT_HISTORY_HINDI = listOf("कितना चुकाया", "कितना वापस", "भुगतान इतिहास")

    private val BALANCE_QUERY_CUE = Regex(
        """\b(owe|owes|owed|outstanding|principal(?:\s+amount)?|will\s+i\s+(?:get|receive)|get\s+from|receive\s+from|baaki|baki|balance|kitna\s+dena|kitna\s+milega|kitna\s+lena|kitna\s+(dega|degi|dene)|lena\s+hai|milega|paisa\s+bahar)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BALANCE_QUERY_HINDI = listOf("बकाया", "कितना देना", "कितना बाकी", "मूलधन", "मिलना है", "लेना है")

    private val MONTHLY_SUMMARY_EXPLICIT_CUE = Regex(
        """\b(monthly summary|this month|last month|is mahine|pichle mahine)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTHLY_SUMMARY_HINDI = listOf("मासिक", "इस महीने", "पिछले महीने")

    val ALL_LOANS_CUE = Regex(
        """\b(in\s+total|total\s+of|all\s+loans|all\s+borrowers|all\s+lenders|all\s+people|from\s+all|of\s+all|for\s+all|what\s+about\s+all|how\s+about\s+all|both\s+loans|both\s+borrowers|both\s+lenders|both\s+of\s+them|both|everyone|everybody|overall|altogether|combined|sabka|sabhi|sab|dono\s+loan|dono|kul)\b|\ball\s*\??$""",
        RegexOption.IGNORE_CASE,
    )
    val ALL_LOANS_HINDI = listOf("सबका", "सभी का", "सभी उधारकर्ता", "दोनों लोन", "दोनों कर्ज़", "दोनों", "कुल", "सभी लोन", "सभी कर्ज़", "सभी")

    private val INTEREST_QUERY_CUE = Regex(
        """\b(interest|intrest|interst|intarest|intrst|byaj|byaaj|byaaz|vyaj|vyaaj|biyaj)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val INTEREST_QUERY_HINDI = listOf("ब्याज")

    private val NON_INTEREST_SWITCH_CUE = Regex(
        """\b(total|principal|owe|owed|repayment|repayments|lent|overdue|monthly summary|transaction history|transactions)\b""",
        RegexOption.IGNORE_CASE,
    )

    val FOLLOW_UP_PREFIX_CUE = Regex("""^(what about|how about|and |aur |or |for |till |by |what if|then )""", RegexOption.IGNORE_CASE)

    val PERSON_PRONOUN = Regex(
        """\b(he|him|his|she|her|hers|they|them|their|uska|uski|uske|unse|unka|unki|unke|inhe|unhe|isse)\b""",
        RegexOption.IGNORE_CASE,
    )
    val PERSON_PRONOUN_HINDI = listOf("उसका", "उसकी", "उसके", "उनसे", "उनका", "उनकी", "उनके", "इसका", "इसकी")

    private val HYPOTHETICAL_CONDITION_CUE = Regex(
        """\b(what\s+if|suppose|assuming|in\s+case|partial\s+payment|part\s+payment|half\s+payment|maan\s+lo|man\s+lo)\b|\b(?:if|agar)\b""",
        RegexOption.IGNORE_CASE,
    )
    // Android English ASR sometimes transcribes "what if" as "what is" before a person + present/base repayment verb.
    private val WHAT_IS_ASR_HYPOTHETICAL_CUE = Regex(
        """\bwhat\s+is\s+(?!(?:the|my|his|her|their|our|a|an|this|that|total|interest|byaj|byaaj|balance|loan|amount|principal|rate|date|repayment|payment|summary|history|it|there|left|due|owed)\b)[a-z\u0900-\u097F]+(?:\s+(?!(?:interest|byaj|byaaj|balance|loan|amount|principal|rate|date|repayment|payment|summary|history)\b)[a-z\u0900-\u097F]+)?\s+(?:(?:give|gives|send|sends|transfer|transfers)\s+(?:me|us|back)|(?:pay|pays|return|returns|repay|repays)(?:\s+(?:me|us|back))?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HYPOTHETICAL_HINDI = listOf("क्या अगर", "अगर ", "यदि ", "मान लो", "मान लीजिए", "पार्शियल पेमेंट", "आंशिक भुगतान")

    private val REPAYMENT_ACTION_CUE = Regex(
        """\b(pay|pays|paid|payment|partial|return|returns|returned|repay|repays|repaid|settle|clear|give(?:s)?\s+(?:me|us|back)|gave\s+(?:me|us|back)|send(?:s)?\s+(?:me|us|back)|transfer(?:s|red)?\s+(?:to\s+)?(?:me|us)|wapas|vapas|lauta|lotaya|chukaya|chuka|jama|dega|degi|deti|de\s+de|de\s+diya)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REPAYMENT_ACTION_HINDI = listOf("लौटा", "वापस", "चुका", "भुगतान", "पेमेंट", "जमा", "देगा", "देगी", "दे दे", "दिया तो", "देती")
    private val LEND_WORD_CUE = Regex("""\b(lend|lends|lent|udhaar|borrow|borrower)\b""", RegexOption.IGNORE_CASE)

    private val EXPLICIT_REPAY_HINGLISH = Regex(
        """\bne\b(?:\s+mujhe|\s+mere\s+ko)?\b.*\b(?:diye|diya|di|wapas\s+(?:kiye|kiya|ki|diye|diya|di|kar\s+(?:diye|diya))|vapas\s+(?:kiye|kiya|ki|diye|diya|di|kar\s+(?:diye|diya))|lauta(?:ya|ye|yi|\s+(?:diye|diya|di))|lotaya|lotaye|chukaya|chukaye|jama\s+(?:kiye|kiya|ki|kar\s+(?:diye|diya))|paid|returned|repaid)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLICIT_REPAY_HINDI = Regex(
        """(?<![\p{L}\p{M}])ने(?:\s+मुझे)?.*(?:लौटा(?:या|ये|ए|ई|\s*(?:दिए|दिया|दी))|वापस\s*(?:किए|किया|की|दिए|दिया|दी|कर\s*(?:दिए|दिया|दी))|चुका(?:या|ये|ए|ई|\s*(?:दिए|दिया|दी))|जमा\s*(?:किए|किया|की|कर\s*(?:दिए|दिया|दी))|भुगतान\s*(?:किया|की|कर\s*(?:दिया|दी))|(?:दिए|दिया|दी))(?!\p{L})""",
    )
    private val EXPLICIT_REPAY_ENGLISH = Regex("""\b(?:paid|returned|repaid|gave\s+back)\b""", RegexOption.IGNORE_CASE)

    private val FUTURE_REPAY_PROMISE_ENGLISH = Regex(
        """\b(?:will\s+(?:return|repay|pay(?:\s+back)?|give\s+back|settle|clear)|going\s+to\s+(?:return|repay|pay)|promises?\s+to\s+(?:return|repay|pay))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FUTURE_REPAY_PROMISE_HINGLISH = Regex(
        """\b(?:lauta\s+(?:dega|degi|denge)|lautayega|lautayegi|wapas\s+(?:karega|karegi|karenge|kar\s+(?:dega|degi)|dega|degi)|vapas\s+(?:karega|karegi|dega|degi)|chuka\s+(?:dega|degi|denge)|(?:kal|agale|agle|next)\b.*\b(?:dega|degi|denge))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FUTURE_REPAY_PROMISE_HINDI = Regex(
        """(?:लौटा\s*(?:देगा|देगी|देंगे)|लौटाएगा|लौटाएगी|वापस\s*(?:करेगा|करेगी|कर\s*(?:देगा|देगी)|देगा|देगी)|चुका\s*(?:देगा|देगी|देंगे)|भुगतान\s*(?:कर\s*(?:देगा|देगी|देंगे)|करेगा|करेगी|करेंगे))""",
    )

    val QUESTION_START_OR_INTERROGATIVE = Regex(
        """\b(?:when|did|how\s+much|kitna|kitne|kitni|kab|kya|who|which)\b|\?""",
        RegexOption.IGNORE_CASE,
    )
    private val QUERY_COMMAND_CUE = Regex(
        """\b(?:show|batao|dikhao|hisaab|summary|details|overdue)\b|(?<![\p{L}\p{M}])(?:बताओ|दिखाओ|हिसाब|विवरण|अवधि-पार)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )
    val REFERENCES_THIS_LOAN_CUE = Regex(
        """\b(this loan|the loan|it\b|pending loan|pending proposal|is loan|ye loan|yeh loan)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ENGLISH_LEND_VERB = Regex(
        """\b(?:i\s+lent|lent\s+[a-z]|lend\s+[a-z]|(?:give|gave)\s+(?!(?:me|us|back)\b)[a-z]+\s+(?:\d+(?:\.\d+)?|₹|rs)|(?:give|gave)\s+(?:(?:a\s+)?loan\b|(?!(?:me|us|back)\b)(?:[a-z]+|\d+(?:\.\d+)?|₹|rs).*?\b(?:to\s+[a-z]+|loan|rupees|rs|₹|interest))|(?:grant|granted|issue|issued|extend|extended|sanction|sanctioned|disburse|disbursed)\s+(?:(?:a\s+)?loan\b|[a-z]+\s+(?:(?:a\s+)?loan\b|(?:\d+(?:\.\d+)?|₹|rs|rupees)\b))|borrowed\b.*\b(?:from\s+me|rupees|rs|₹|thousand|lakh|\d)|(?:took|taken)\b(?:\s+a\s+loan(?:\s+of)?)?.*\bfrom\s+me\b|\btook\s+(?:[\d,]+|₹|rs|a\s+loan\s+of\s+[\d,]+|one|two|three|four|five|ten|twenty|fifty)\b.*\b(?:rupees|rs|₹|interest|percent|%|return|repay)|create\s+(?:a\s+)?loan|add\s+(?:a\s+)?loan)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINGLISH_LEND_CUE = Regex(
        """\bko\b.*\b(?:udhaar|udhar|loan|diye|diya)\b|\b(?:ne\s+)?(?:mujh\s*se|mere\s*se|ham\s*se|hum\s*se)\b.*\b(?:udhaar|udhar|loan|liye|liya)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINDI_LEND_CUE = Regex("""को.*(?:उधार|लोन|कर्ज़|कर्ज|ऋण|दिए|दिया)|(?:मुझ\s*से|मेरे\s*से|हम\s*से).*(?:उधार|लोन|कर्ज़|कर्ज|ऋण|लिए|लिया)""")
    private val QUERY_ABOUT_LOAN_CUE = Regex(
        """\b(?:when\s+did|did\s+[a-z\u0900-\u097F]+\s+(?:take|took|borrow)|has\s+[a-z\u0900-\u097F]+\s+taken|how\s+much|is\s+this|what\s+is|who\s+owes|who\s+took|which\s+loan|kitna|kitne|kitni|kab|kaun)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val POSTPOSITION_MERE_SE = Regex("""\b(?:mujh\s*se|mere\s*se|ham\s*se|hum\s*se|from\s+me)\b|मुझ\s*से|मेरे\s*से|हम\s*से""", RegexOption.IGNORE_CASE)
    private val POSTPOSITION_KO = Regex("""\bko\b|(?<![\p{L}\p{M}])को(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
    private val POSTPOSITION_NE = Regex("""\bne\b|(?<![\p{L}\p{M}])ने(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)

    /** Runs full deterministic grammatical-role, direction, and tense analysis over [text]. */
    fun analyze(text: String): GrammaticalRoleAnalysis {
        val createLoan = looksLikeCreateLoanStatement(text)
        val explicitRepay = looksLikeExplicitRepaymentStatement(text)
        val hypothetical = looksLikeHypotheticalRepayment(text)
        val futurePromise = isFutureRepaymentPromise(text)
        val interestQ = looksLikeInterestQuery(text)
        val balanceQ = looksLikeBalanceQuery(text)
        val detailsQ = looksLikeLoanDetailsQuery(text)
        val historyQ = looksLikeRepaymentHistoryQuery(text)
        val editReq = looksLikeEditRequest(text)
        val question = isQuestionOrInterrogative(text)

        val evidence = mutableListOf<String>()
        if (POSTPOSITION_MERE_SE.containsMatchIn(text)) evidence += "from_me/mere_se"
        if (POSTPOSITION_KO.containsMatchIn(text)) evidence += "ko"
        if (POSTPOSITION_NE.containsMatchIn(text)) evidence += "ne"
        if (futurePromise) evidence += "future_promise"
        if (hypothetical) evidence += "hypothetical"

        val direction = when {
            createLoan || POSTPOSITION_MERE_SE.containsMatchIn(text) -> MoneyDirection.SPEAKER_TO_PERSON
            explicitRepay || futurePromise -> MoneyDirection.PERSON_TO_SPEAKER
            else -> MoneyDirection.UNKNOWN
        }
        val tense = when {
            hypothetical -> UtteranceTense.HYPOTHETICAL
            question -> UtteranceTense.QUERY
            createLoan || explicitRepay -> UtteranceTense.COMPLETED
            futurePromise -> UtteranceTense.FUTURE_PROMISE
            interestQ || balanceQ || detailsQ || historyQ || QUERY_COMMAND_CUE.containsMatchIn(text) -> UtteranceTense.QUERY
            editReq -> UtteranceTense.EDIT_OR_REQUEST
            else -> UtteranceTense.UNKNOWN
        }
        return GrammaticalRoleAnalysis(
            direction = direction,
            tense = tense,
            postpositionEvidence = evidence,
            isCreateLoanStatement = createLoan,
            isExplicitRepaymentStatement = explicitRepay,
            isHypotheticalRepayment = hypothetical,
            isFutureRepaymentPromise = futurePromise,
            isInterestQuery = interestQ,
            isBalanceQuery = balanceQ,
            isLoanDetailsQuery = detailsQ,
            isRepaymentHistoryQuery = historyQ,
            isPortfolioQuery = looksLikePortfolioQuery(text),
            isExplicitMonthSummary = looksLikeExplicitMonthSummary(text),
            isNonInterestSwitch = looksLikeNonInterestSwitch(text),
            isEditRequest = editReq,
            hasNewLoanCue = hasNewLoanCue(text),
            hasAllLoansCue = hasAllLoansCue(text),
            hasPersonPronoun = containsPersonPronoun(text),
            isQuestionOrInterrogative = question,
            referencesThisLoan = referencesThisLoan(text),
            hasFollowUpPrefix = hasFollowUpPrefix(text),
        )
    }

    fun looksLikeCreateLoanStatement(text: String): Boolean {
        if (text.isBlank()) return false
        if (text.contains("gave back", ignoreCase = true) ||
            EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) ||
            EXPLICIT_REPAY_HINDI.containsMatchIn(text) ||
            EXPLICIT_REPAY_ENGLISH.containsMatchIn(text)
        ) return false
        if (HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) && !ENGLISH_LEND_VERB.containsMatchIn(text)) return false
        if (QUERY_ABOUT_LOAN_CUE.containsMatchIn(text) || text.trim().endsWith("?")) return false
        if (ENGLISH_LEND_VERB.containsMatchIn(text)) return true
        if ((HINGLISH_LEND_CUE.containsMatchIn(text) || HINDI_LEND_CUE.containsMatchIn(text)) &&
            !EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) &&
            !EXPLICIT_REPAY_HINDI.containsMatchIn(text)
        ) return true
        return false
    }

    fun looksLikeHypotheticalRepayment(text: String): Boolean {
        if (text.isBlank() || ContextManager.looksLikeLedgerSummaryMessage(text)) return false
        val isConceptualBasisComparison = (text.contains(" vs ", ignoreCase = true) || text.contains(" or ", ignoreCase = true)) &&
            text.contains("remaining", ignoreCase = true) && text.contains("full", ignoreCase = true) &&
            !text.any { it.isDigit() }
        if (isConceptualBasisComparison) return false
        val hasAsrWhatIsHypothetical = WHAT_IS_ASR_HYPOTHETICAL_CUE.containsMatchIn(text) && !LEND_WORD_CUE.containsMatchIn(text)
        val hasCondition = hasAsrWhatIsHypothetical || HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) || HYPOTHETICAL_HINDI.any { text.contains(it) }
        val hasRepay = hasAsrWhatIsHypothetical || REPAYMENT_ACTION_CUE.containsMatchIn(text) || REPAYMENT_ACTION_HINDI.any { text.contains(it) }
        if (hasCondition && hasRepay) return true
        return (text.contains("partial payment", ignoreCase = true) || text.contains("पार्शियल पेमेंट") || text.contains("आंशिक भुगतान")) &&
            !LEND_WORD_CUE.containsMatchIn(text)
    }

    fun looksLikeExplicitRepaymentStatement(text: String): Boolean {
        if (text.isBlank() || looksLikeHypotheticalRepayment(text)) return false
        if (EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) || EXPLICIT_REPAY_HINDI.containsMatchIn(text)) {
            return !QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text)
        }
        if (EXPLICIT_REPAY_ENGLISH.containsMatchIn(text)) {
            return !QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text) && !LEND_WORD_CUE.containsMatchIn(text)
        }
        return false
    }

    /** True when [text] promises a future repayment ("Woh kal lauta dega", "will return next month") without completed lending/repayment verbs. */
    fun isFutureRepaymentPromise(text: String): Boolean {
        if (text.isBlank() || looksLikeExplicitRepaymentStatement(text) || isQuestionOrInterrogative(text)) return false
        if (looksLikeInterestQuery(text) || looksLikeBalanceQuery(text) || looksLikeLoanDetailsQuery(text) || looksLikeRepaymentHistoryQuery(text)) return false
        return FUTURE_REPAY_PROMISE_ENGLISH.containsMatchIn(text) ||
            FUTURE_REPAY_PROMISE_HINGLISH.containsMatchIn(text) ||
            FUTURE_REPAY_PROMISE_HINDI.containsMatchIn(text)
    }

    fun hasNewLoanCue(text: String): Boolean =
        text.isNotBlank() && (NEW_LOAN_CUE.containsMatchIn(text) || NEW_LOAN_HINDI.any { text.contains(it) })

    fun looksLikeEditRequest(text: String): Boolean =
        text.isNotBlank() && !hasNewLoanCue(text) && (EDIT_CUE.containsMatchIn(text) || EDIT_HINDI_CUE.containsMatchIn(text))

    fun hasAllLoansCue(text: String): Boolean =
        text.isNotBlank() && (ALL_LOANS_CUE.containsMatchIn(text) || ALL_LOANS_HINDI.any { text.contains(it) })

    fun looksLikePortfolioQuery(text: String): Boolean =
        PORTFOLIO_QUERY_CUE.containsMatchIn(text) || PORTFOLIO_QUERY_HINDI.any { text.contains(it) }

    fun looksLikeLoanDetailsQuery(text: String): Boolean =
        text.isNotBlank() && (
            LOAN_DETAILS_CUE.containsMatchIn(text) ||
                LOAN_DETAILS_HINDI.any { text.contains(it) } ||
                (text.contains("कब") && listOf("लोन", "कर्ज़", "कर्ज", "ऋण", "उधार", "दिया", "लिया", "लिए").any { text.contains(it) })
            )

    fun looksLikeRepaymentHistoryQuery(text: String): Boolean =
        text.isNotBlank() && (REPAYMENT_HISTORY_CUE.containsMatchIn(text) || REPAYMENT_HISTORY_HINDI.any { text.contains(it) })

    fun looksLikeBalanceQuery(text: String): Boolean =
        text.isNotBlank() && (BALANCE_QUERY_CUE.containsMatchIn(text) || BALANCE_QUERY_HINDI.any { text.contains(it) })

    fun looksLikeExplicitMonthSummary(text: String): Boolean =
        text.isNotBlank() && (MONTHLY_SUMMARY_EXPLICIT_CUE.containsMatchIn(text) || MONTHLY_SUMMARY_HINDI.any { text.contains(it) })

    fun looksLikeInterestQuery(text: String): Boolean =
        text.isNotBlank() && (INTEREST_QUERY_CUE.containsMatchIn(text) || INTEREST_QUERY_HINDI.any { text.contains(it) })

    fun looksLikeNonInterestSwitch(text: String): Boolean =
        NON_INTEREST_SWITCH_CUE.containsMatchIn(text)

    fun containsPersonPronoun(text: String): Boolean =
        PERSON_PRONOUN.containsMatchIn(text) || PERSON_PRONOUN_HINDI.any { text.contains(it) }

    fun isQuestionOrInterrogative(text: String): Boolean =
        QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text)

    fun referencesThisLoan(text: String): Boolean =
        REFERENCES_THIS_LOAN_CUE.containsMatchIn(text)

    fun hasFollowUpPrefix(text: String): Boolean =
        FOLLOW_UP_PREFIX_CUE.containsMatchIn(text.trim())

    fun isEchoOfUser(candidate: String, userText: String): Boolean {
        if (userText.isBlank() || candidate.isBlank()) return false
        val normCand = candidate.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val normUser = userText.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        return normCand == normUser || (normUser.length >= 10 && normCand.contains(normUser) && normCand.length <= normUser.length + 12)
    }
}
