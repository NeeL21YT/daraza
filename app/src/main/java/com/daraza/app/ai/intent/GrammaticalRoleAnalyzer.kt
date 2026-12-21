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
    val isNegatedNonPaymentHypothetical: Boolean = false,
    val isSpeakerBorrowedStatement: Boolean = false,
    val isOutstandingObligation: Boolean = false,
    val isHypotheticalRateComparison: Boolean = false,
    val isCloseLoanRequest: Boolean = false,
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
    private val EDIT_TERM_OVERRIDE_CUE = Regex(
        """\b(?:interest\s+rate|rate|due\s+date|maturity|tarikh|tareekh|loan\s+type|fixed[- ]?term|open[- ]?ended)\b|ब्याज\s+दर|अंतिम\s+तिथि|तारीख""",
        RegexOption.IGNORE_CASE,
    )
    private val SPEAKER_BORROWED_CUE = Regex(
        """(?:\b(?:maine|mene|main|mai|humne|hamne|i)\b|(?<![\p{L}\p{M}])(?:मैंने|मैने|मैं|हमने)(?![\p{L}\p{M}]))[^\n;]*?(?:\bse\b|(?<![\p{L}\p{M}])से(?![\p{L}\p{M}]))[^\n;]*?(?:\b(?:liye|liya|udhaar\s+liya|udhar\s+liya|loan\s+liya)\b|(?<![\p{L}\p{M}])(?:लिए|लिया)(?![\p{L}\p{M}]))|\bi\s+(?:borrowed|took\s+(?:a\s+)?loan(?:\s+of)?)\b[^\n;]*?\bfrom\b""",
        RegexOption.IGNORE_CASE,
    )
    private val OUTSTANDING_OBLIGATION_CUE = Regex(
        """(?:\bne\b|(?<![\p{L}\p{M}])ने(?![\p{L}\p{M}]))[^\n;]*?(?:\bdene\s+hain?\b|\bdena\s+(?:hai|ba?ki)\b|\bchukane\s+hain?\b|\blautane\s+hain?\b|(?<![\p{L}\p{M}])(?:देने\s+हैं|देना\s+(?:है|बाकी)|चुकाने\s+हैं|लौटाने\s+हैं)(?![\p{L}\p{M}]))""",
        RegexOption.IGNORE_CASE,
    )
    private val RATE_COMPARISON_CUE = Regex(
        """\b(?:ki\s+jagah|instead\s+of|difference|fark|compare|kya\s+hoga|kitna\s+hoga|what\s+difference)\b|की\s+जगह|के\s+बदले|अंतर|फ़र्क|फर्क|क्या\s+होगा|कितना\s+होगा""",
        RegexOption.IGNORE_CASE,
    )
    private val CLOSE_LOAN_CUE = Regex(
        """\b(?:loan|karz|karj)\s+(?:close|settle|band|khatam)\b|\b(?:close|settle)\s+(?:the\s+|this\s+)?(?:[a-z]+'?s\s+)?loan\b|(?:लोन|कर्ज़|कर्ज)\s+(?:बंद|खत्म|चुकता)""",
        RegexOption.IGNORE_CASE,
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
        """\b(when\s+(?:did|was|were)|when\s+(?:[a-z\u0900-\u097F]+\s+)?(?:take|took|borrow|borrowed|get|got|give|gave|lend|lent)|[a-z\u0900-\u097F]+\s+when\s+(?:take|took|borrow|borrowed|lend|lent)|which date|what date|loan date|lending date|loan\s+start|start\s+date|took\s+(?:a\s+|the\s+)?loans?|take\s+(?:a\s+|the\s+)?loans?|taken\s+(?:a\s+|the\s+)?loans?|kab\s+loan|loan\s+kab|kab\s+diya|kab\s+liya|kab\s+liye|kab\s+udhaar|udhaar\s+kab|tarikh|tareekh|loan details)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LOAN_DETAILS_HINDI = listOf("कब लोन", "लोन कब", "कब कर्ज़", "कर्ज़ कब", "कब कर्ज", "कब दिया", "कब लिया", "कब उधार", "तारीख")

    private val REPAYMENT_HISTORY_CUE = Regex(
        """\b(repayment history|payment history|paid back|repaid|repayments?\b|wapas\s+kiya|wapas\s+kiye|kitna\s+chukaya|kitna\s+wapas|ne\s+kitna\s+(wapas|vapas))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REPAYMENT_HISTORY_HINDI = listOf("कितना चुकाया", "कितना वापस", "भुगतान इतिहास")

    private val BALANCE_QUERY_CUE = Regex(
        """\b(owe|owes|owed|outstanding|principal(?:\s+amount)?|will\s+i\s+(?:get|receive)|(?:take|get|receive)\s+from|how\s+much\s+(?:take|get|pending|due|balance|balnce|balanc|blnc|amout|mony)|(?:has|have|need(?:s)?)\s+to\s+pay|to\s+pay\s+me|balnce|balanc|blnc|blnce|pending|amout|baaki|baki|balance|kitna\s+dena|kitna\s+milega|kitna\s+lena|kitna\s+(dega|degi|dene)|dena\s+hoga|deni\s+hogi|lena\s+hai|milega|paisa\s+bahar)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BALANCE_QUERY_HINDI = listOf("बकाया", "कितना देना", "कितना बाकी", "मूलधन", "मिलना है", "लेना है", "देना होगा", "देनी होगी", "देना पड़ेगा", "देनी पड़ेगी")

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
        """\b(interest|intrest|interst|intarest|intrst|intreset|interet|byaj|byaaj|byaaz|vyaj|vyaaj|biyaj)\b""",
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
        """\b(what\s+if|sup+ose|spose|assuming|assumin|in\s+case|partial\s+payment|part\s+payment|half\s+payment|maan\s+lo|man\s+lo)\b|\b(?:if|agar)\b""",
        RegexOption.IGNORE_CASE,
    )
    // Android English ASR sometimes transcribes "what if" as "what is" before a person + present/base repayment verb.
    private val WHAT_IS_ASR_HYPOTHETICAL_CUE = Regex(
        """\bwhat\s+is\s+(?!(?:the|my|his|her|their|our|a|an|this|that|total|interest|intrest|interst|byaj|byaaj|balance|balnce|loan|amount|principal|rate|date|repayment|payment|summary|history|it|there|left|due|owed)\b)[a-z\u0900-\u097F]+(?:\s+(?!(?:interest|intrest|interst|byaj|byaaj|balance|balnce|loan|amount|principal|rate|date|repayment|payment|summary|history)\b)[a-z\u0900-\u097F]+)?\s+(?:(?:give|gives|giving|send|sends|sending|transfer|transfers)\s+(?:(?:me|us|back)\b|\d[\d,.]*(?:rs|k)?\b|₹|\b(?:rs\.?|rupp?ees?)\b)|(?:pay|pays|paying|return|returns|returning|repay|repays)(?:\s+(?:(?:me|us|back)\b|\d[\d,.]*(?:rs|k)?\b|₹|\b(?:rs\.?|rupp?ees?)\b))?(?=$|\s|[,?.!]))""",
        RegexOption.IGNORE_CASE,
    )
    private val HYPOTHETICAL_HINDI = listOf("क्या अगर", "अगर ", "यदि ", "मान लो", "मान लीजिए", "पार्शियल पेमेंट", "आंशिक भुगतान")

    private val REPAYMENT_ACTION_CUE = Regex(
        """\b(pay|pays|paying|paid|payment|partial|return|returns|returning|returned|repay|repays|repaid|settle|clear|give(?:s|n)?\s+(?:me|us|back)|giving\s+(?:me|us|back)|gave\s+(?:me|us|back)|(?<!\bi\s)\b(?:give(?:s)?|giving)\s+(?:\d[\d,.]*(?:rs|k)?|₹|rs\.?|rupp?ees?|rupaye)|send(?:s|ing)?\s+(?:me|us|back)|transfer(?:s|red)?\s+(?:to\s+)?(?:me|us)|wapas|vapas|lauta|lotaya|chukaya|chuka|jama|dega|degi|deti|de\s+de|de\s+diya)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REPAYMENT_ACTION_HINDI = listOf("लौटा", "वापस", "चुका", "भुगतान", "पेमेंट", "जमा", "देगा", "देगी", "दे दे", "दिया तो", "देती")
    private val LEND_WORD_CUE = Regex("""\b(lend|lends|lent|udhaar|borrow|borrower)\b""", RegexOption.IGNORE_CASE)

    private val NEGATED_REPAY_EN_CUE = Regex(
        """\b(?:(?:doesn['’]?t|doesnt|don['’]?t|dont|didn['’]?t|didnt|won['’]?t|wont|wouldn['’]?t|wouldnt|can['’]?t|cant|couldn['’]?t|couldnt|hasn['’]?t|hasnt|haven['’]?t|havent|isn['’]?t|isnt|aren['’]?t|arent)\s+(?:\w+\s+)?|(?:does|do|did|will|would|has|have|is|are)\s+not\s+(?:\w+\s+)?|\bnever\s+|\bfails?\s+to\s+|\bstops?\s+)(?:pay|pays|paying|paid|repay|repays|repaying|repaid|return|returns|returning|returned|give|gives|giving|gave|send|sends|sending|settle|clear)\b|\b(?:no|zero)\s+(?:re)?payments?\b|\b(?:makes?|made)\s+no\s+(?:re)?payments?\b|\bnothing\s+(?:is\s+|gets?\s+)?(?:re)?paid\b|\bnothing\s+(?:is\s+)?returned\b|\b(?:pay|pays|paying|paid|repay|repays|return|returns)\s+(?:nothing|zero)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val WITHOUT_REPAY_CUE = Regex(
        """\bwithout\s+(?:any\s+)?(?:re)?(?:pay(?:ing|ment)?|return(?:ing)?|mak(?:e|ing)\s+(?:a\s+)?(?:re)?payment)\b|\bbina\s+(?:kisi\s+)?(?:bhugtan|payment|wapas|vapas|lautaye|chukaye|diye)\b|बिना\s+(?:किसी\s+)?(?:भुगतान|पेमेंट|लौटाए|वापस\s+किए|चुकाए|दिए)""",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATED_REPAY_HINGLISH_CUE = Regex(
        """\b(?:nahi|nahin|na)\s+(?:de(?:ti|ta|te|gi|ga|nge|ne|ya)?|diya|diye|di|lauta(?:y[aei]|ti|ta|na|ya|ye)?|wapas|vapas|chuka(?:y[aei]|ti|ta|ya|ye)?|bhugtan|payment|pay)\b|\b(?:pais[ae]|payment|bhugtan|wapas|vapas|kuch)\s+(?:bhi\s+)?(?:nahi|nahin)\s*(?:de|diya|diye|lauta|chuka|kiya|kiye|hua|hui|kare|karti|karta|deti|deta|degi|dega)\b|\bkoi\s+(?:bhi\s+)?(?:bhugtan|payment|wapas|vapas)\s+(?:nahi|nahin|na)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATED_REPAY_HINDI_CUE = Regex(
        """(?<![\p{L}\p{M}])(?:नहीं|न)\s*(?:लौटा(?:ए|ती|ता|ते|या|ये|देगी|देगा|ना)?|वापस\s*(?:करती|करता|करते|करेगी|करेगा|करे|की|किया|किए|देती|देता|देगी|देगा)?|चुका(?:ए|ती|ता|ते|या|ये|ना)?|दे(?:ती|ता|ते|गी|गा|ंगे|ने)?|दिया|दिए|दी|भुगतान|पेमेंट)|(?:पैसे|राशि|भुगतान|पेमेंट|वापस|कुछ\s+भी)\s+(?:नहीं|न)\s*(?:दे|दी|दिया|दिए|लौटा|चुका|कर|हो|हुआ|हुई)|(?:लौटा|वापस|चुका|भुगतान|पेमेंट)\s*(?:करती|करता|देती|देता|की|किया|किए|हो)?\s*(?:नहीं|न)(?![\p{L}\p{M}])""",
    )
    private val POSITIVE_REPAY_AFTER_CONTRAST_CUE = Regex(
        """(?:\b(?:but|however|instead|phir|fir)\b|पर|लेकिन|बल्कि|फिर)[^\n]*?(?:\b(?:pay|pays|paid|return|returns|returned|repay|repays|repaid|give|gives|gave|dega|degi|de|diye|diya)\b|लौटा|वापस|चुका|दे)[^\n]*?\d""",
        RegexOption.IGNORE_CASE,
    )

    private val EXPLICIT_REPAY_HINGLISH = Regex(
        """\bne\b(?:\s+mujhe|\s+mere\s+ko)?\b.*\b(?:diye|diya|di|wapas\s+(?:kiye|kiya|ki|diye|diya|di|kar\s+(?:diye|diya))|vapas\s+(?:kiye|kiya|ki|diye|diya|di|kar\s+(?:diye|diya))|lauta(?:ya|ye|yi|\s+(?:diye|diya|di))|lotaya|lotaye|chukaya|chukaye|jama\s+(?:kiye|kiya|ki|kar\s+(?:diye|diya))|repay(?:\s+(?:kiye|kiya|ki|kar\s+(?:diye|diya)))?|paid|returned|repaid)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLICIT_REPAY_HINDI = Regex(
        """(?<![\p{L}\p{M}])ने(?:\s+मुझे)?.*(?:लौटा(?:या|ये|ए|ई|\s*(?:दिए|दिया|दी))|वापस\s*(?:किए|किया|की|दिए|दिया|दी|कर\s*(?:दिए|दिया|दी))|चुका(?:या|ये|ए|ई|\s*(?:दिए|दिया|दी))|जमा\s*(?:किए|किया|की|कर\s*(?:दिए|दिया|दी))|भुगतान\s*(?:किया|की|कर\s*(?:दिया|दी))|(?<![\p{L}\p{M}])(?:दिए|दिया|दी)(?![\p{L}\p{M}]))""",
    )
    private val EXPLICIT_REPAY_ENGLISH = Regex(
        """\b(?:paid|returned|repaid|gave\s+(?:me|us|back)|(?:received|got)\s+(?:[\d,]+(?:rs|k)?|₹|rs\.?|rupp?ees?|money|payment|two|three|four|five|ten).*?\bfrom\s+[a-z\u0900-\u097F]+|(?<!\b(?:i|we|you|they|will|would|should|can|may|to)\s)(?!(?:i|we|you|they|he|she|it|please|to|will|would|should|can|may)\s)[a-z\u0900-\u097F]+\s+(?:(?:give|gives|pay|pays|send|sends)\s+(?:me|us|back)|return(?:s)?\s+(?:(?:me|us|back)\b|[\d,]+(?:rs|k)?\b|₹|\b(?:rs\.?|rupp?ees?)\b)))""",
        RegexOption.IGNORE_CASE,
    )

    private val FUTURE_REPAY_PROMISE_ENGLISH = Regex(
        """\b(?:will\s+(?:return|repay|pay(?:\s+back)?|give\s+(?:me|us|back)|send\s+(?:me|us)|settle|clear)|going\s+to\s+(?:return|repay|pay)|promises?\s+to\s+(?:return|repay|pay))\b""",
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
        """\b(?:i\s+lent|lent\s+[a-z]|lend\s+[a-z]|(?:give|gave|giving)\s+(?!(?:me|us|back)\b)[a-z]+\s+(?:\d+(?:\.\d+)?|₹|rs|rupp?ees?|five|two|three|one|ten|twenty|fifty|thousand|hazaar|lakh)|\bi\s+(?:give|gave|giving)\s+(?:\d+(?:\.\d+)?|₹|rs).*?\b(?:to\s+(?!(?:me|us)\b)[a-z]+|loan|rupp?ees?|rs|₹|interest|intrest)|(?:give|gave|giving)\s+(?:(?:a\s+)?loan\b|(?!(?:me|us|back)\b)[a-z]+\s+.*?\b(?:to\s+[a-z]+|loan|rupp?ees?|rs|₹|interest|intrest)|(?:\d[\d,.]*|₹|rs\.?)\s*.*?\bto\s+(?!(?:me|us)\b)[a-z]+)|(?:grant|granted|issue|issued|extend|extended|sanction|sanctioned|disburse|disbursed)\s+(?:(?:a\s+)?loan\b|[a-z]+\s+(?:(?:a\s+)?loan\b|(?:\d+(?:\.\d+)?|₹|rs|rupees)\b))|borrows?\b.*\b(?:from\s+me|rupp?ees?|rs|₹|thousand|lakh|\d)|borrowed\b.*\b(?:from\s+me|rupp?ees?|rs|₹|thousand|lakh|\d)|(?:took|take|taken)\b(?:\s+a\s+loan(?:\s+of)?)?.*\bfrom\s+me\b|\b(?:took|take)\s+(?:[\d,]+|₹|rs|a\s+loan\s+of\s+[\d,]+|one|two|three|four|five|ten|twenty|fifty)\b.*\b(?:rupp?ees?|rs|₹|interest|intrest|percent|%|return|repay)|create\s+(?:a\s+)?loan|add\s+(?:a\s+)?loan|loan\s+(?:to\s+)?(?!(?:me|us|detail|date|type)\b)[a-z]+\s+(?:\d+(?:\.\d+)?|₹|rs|rupp?ees?))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINGLISH_LEND_CUE = Regex(
        """\bko\b.*\b(?:udhaar|udhar|loan|diye|diya)\b|\b(?:ne\s+)?(?:mujh\s*se|mere\s*se|ham\s*se|hum\s*se)\b.*\b(?:udhaar|udhar|loan|liye|liya)\b|\b(?!(?:maine|mene|main|mai|humne|hamne|usne)\b)[a-z]{2,30}\s+ne\s+(?:(?:mujhe|mujh\s*se|mere\s*se|ham\s*se|hum\s*se)\s+)?(?:₹|rs\.?|\d|udhaar|udhar|loan).*?\b(?:liye|liya)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINDI_LEND_CUE = Regex("""को.*(?:उधार|लोन|कर्ज़|कर्ज|ऋण|दिए|दिया)|(?:मुझ\s*से|मेरे\s*से|हम\s*से).*(?:उधार|लोन|कर्ज़|कर्ज|ऋण|लिए|लिया)|(?<![\p{L}\p{M}])(?!(?:मैंने|मैने|मैं|हमने|उसने)(?![\p{L}\p{M}]))[\p{L}\p{M}]{2,30}\s+ने\s+(?:(?:मुझे|मुझ\s*से|मेरे\s*से|हम\s*से)\s+)?(?:₹|[\d,]+|उधार|लोन|कर्ज़|कर्ज|ऋण|[^\n;]*?(?:रुपये|रुपए|रूपये|रूपए|हज़ार|हजार|लाख)).*?(?:लिए|लिया)(?![\p{L}\p{M}])""")
    private val QUERY_ABOUT_LOAN_CUE = Regex(
        """^(?:when|which\s+date|what\s+date)\b|\b(?:when\s+(?:did|was|were)|when\s+(?:[a-z\u0900-\u097F]+\s+)?(?:take|took|borrow|borrowed|get|got)|did\s+[a-z\u0900-\u097F]+\s+(?:take|took|borrow)|has\s+[a-z\u0900-\u097F]+\s+taken|how\s+much|is\s+this|what\s+is|who\s+owes?|who\s+took|which\s+loan|kitna|kitne|kitni|kab|kaun)\b""",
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
        val negatedNonPaymentHypothetical = isNegatedNonPaymentHypothetical(text)
        val speakerBorrowed = isSpeakerBorrowedStatement(text)
        val outstandingObligation = isOutstandingObligationStatement(text)
        val hypotheticalRateCmp = isHypotheticalRateComparison(text)
        val closeLoanReq = isCloseLoanRequest(text)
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
        if (negatedNonPaymentHypothetical) evidence += "negated_non_payment"
        if (speakerBorrowed) evidence += "speaker_borrowed"
        if (outstandingObligation) evidence += "outstanding_obligation"

        val direction = when {
            speakerBorrowed -> MoneyDirection.PERSON_TO_SPEAKER
            createLoan || POSTPOSITION_MERE_SE.containsMatchIn(text) -> MoneyDirection.SPEAKER_TO_PERSON
            explicitRepay || futurePromise -> MoneyDirection.PERSON_TO_SPEAKER
            else -> MoneyDirection.UNKNOWN
        }
        val tense = when {
            negatedNonPaymentHypothetical || hypotheticalRateCmp || outstandingObligation -> UtteranceTense.QUERY
            hypothetical -> UtteranceTense.HYPOTHETICAL
            question -> UtteranceTense.QUERY
            createLoan || explicitRepay -> UtteranceTense.COMPLETED
            futurePromise -> UtteranceTense.FUTURE_PROMISE
            interestQ || balanceQ || detailsQ || historyQ || QUERY_COMMAND_CUE.containsMatchIn(text) -> UtteranceTense.QUERY
            editReq || closeLoanReq -> UtteranceTense.EDIT_OR_REQUEST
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
            isNegatedNonPaymentHypothetical = negatedNonPaymentHypothetical,
            isSpeakerBorrowedStatement = speakerBorrowed,
            isOutstandingObligation = outstandingObligation,
            isHypotheticalRateComparison = hypotheticalRateCmp,
            isCloseLoanRequest = closeLoanReq,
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
        if (isSpeakerBorrowedStatement(text) || isOutstandingObligationStatement(text)) return false
        if (text.contains("gave back", ignoreCase = true) ||
            EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) ||
            EXPLICIT_REPAY_HINDI.containsMatchIn(text) ||
            EXPLICIT_REPAY_ENGLISH.containsMatchIn(text)
        ) return false
        if (looksLikeHypotheticalRepayment(text)) return false
        if (HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) && !ENGLISH_LEND_VERB.containsMatchIn(text)) return false
        if (QUERY_ABOUT_LOAN_CUE.containsMatchIn(text) || text.trim().endsWith("?")) return false
        if (ENGLISH_LEND_VERB.containsMatchIn(text)) return true
        if ((HINGLISH_LEND_CUE.containsMatchIn(text) || HINDI_LEND_CUE.containsMatchIn(text)) &&
            !EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) &&
            !EXPLICIT_REPAY_HINDI.containsMatchIn(text)
        ) return true
        return looksLikeVerblessKoLoanStatement(text)
    }

    private fun looksLikeVerblessKoLoanStatement(text: String): Boolean {
        if (!POSTPOSITION_KO.containsMatchIn(text)) return false
        if (QUERY_COMMAND_CUE.containsMatchIn(text) ||
            BALANCE_QUERY_CUE.containsMatchIn(text) ||
            BALANCE_QUERY_HINDI.any { text.contains(it) } ||
            LOAN_DETAILS_CUE.containsMatchIn(text) ||
            LOAN_DETAILS_HINDI.any { text.contains(it) } ||
            REPAYMENT_HISTORY_CUE.containsMatchIn(text) ||
            REPAYMENT_HISTORY_HINDI.any { text.contains(it) } ||
            PORTFOLIO_QUERY_HINDI.any { text.contains(it) } ||
            REPAYMENT_ACTION_CUE.containsMatchIn(text) ||
            REPAYMENT_ACTION_HINDI.any { text.contains(it) } ||
            looksLikeEditRequest(text) ||
            isFutureRepaymentPromise(text)
        ) return false
        val hasBorrower = EntityExtractor.extractBorrowerNameFromLoanText(text) != null
        val hasAmount = EntityExtractor.extractExplicitRupeesPaise(text) != null
        val hasTerms = EntityExtractor.extractRateFromText(text) != null ||
            EntityExtractor.parseInterestTypeFromText(text) != null ||
            EntityExtractor.containsOpenEndedCue(text) ||
            EntityExtractor.containsFixedTermCue(text)
        return hasBorrower && hasAmount && hasTerms
    }

    /**
     * Returns the positive repayment clause after a contrast word (e.g. `"but pays 2000 in Feb"` from
     * `"if Rekha doesn't pay in Jan but pays 2000 in Feb"`), so date resolution skips the negated month.
     */
    fun positiveRepayClauseAfterContrast(text: String): String? {
        if (text.isBlank()) return null
        val hasNegation = NEGATED_REPAY_EN_CUE.containsMatchIn(text) ||
            WITHOUT_REPAY_CUE.containsMatchIn(text) ||
            NEGATED_REPAY_HINGLISH_CUE.containsMatchIn(text) ||
            NEGATED_REPAY_HINDI_CUE.containsMatchIn(text)
        if (!hasNegation) return null
        val m = POSITIVE_REPAY_AFTER_CONTRAST_CUE.find(text) ?: return null
        return text.substring(m.range.first)
    }

    /**
     * True when [text] negates a repayment (e.g. "doesn't pay", "didn't pay", "nahi deti", "नहीं दिए", "without paying")
     * without introducing a positive subsequent payment ("but pays 2000 in Feb").
     */
    fun isNegatedNonPaymentStatement(text: String): Boolean {
        if (text.isBlank() || ContextManager.looksLikeLedgerSummaryMessage(text)) return false
        val hasNegation = NEGATED_REPAY_EN_CUE.containsMatchIn(text) ||
            WITHOUT_REPAY_CUE.containsMatchIn(text) ||
            NEGATED_REPAY_HINGLISH_CUE.containsMatchIn(text) ||
            NEGATED_REPAY_HINDI_CUE.containsMatchIn(text)
        return hasNegation && !POSITIVE_REPAY_AFTER_CONTRAST_CUE.containsMatchIn(text)
    }

    /**
     * True when [text] asks a "what if no payment is made" projection question
     * (e.g. "if Rekha doesn't pays me till August 2027 how much she has to pay me"),
     * which must project balance/interest assuming zero repayments rather than ask for a repayment amount.
     */
    fun isNegatedNonPaymentHypothetical(text: String): Boolean {
        if (!isNegatedNonPaymentStatement(text)) return false
        if (WITHOUT_REPAY_CUE.containsMatchIn(text)) return true
        return HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) || HYPOTHETICAL_HINDI.any { text.contains(it) }
    }

    fun looksLikeHypotheticalRepayment(text: String): Boolean {
        if (text.isBlank() || ContextManager.looksLikeLedgerSummaryMessage(text)) return false
        if (isNegatedNonPaymentHypothetical(text)) return false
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

    fun isSpeakerBorrowedStatement(text: String): Boolean {
        if (text.isBlank() || POSTPOSITION_MERE_SE.containsMatchIn(text)) return false
        if (QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text)) return false
        return SPEAKER_BORROWED_CUE.containsMatchIn(text)
    }

    fun isOutstandingObligationStatement(text: String): Boolean {
        if (text.isBlank() || QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text)) return false
        return OUTSTANDING_OBLIGATION_CUE.containsMatchIn(text)
    }

    fun isHypotheticalRateComparison(text: String): Boolean {
        if (text.isBlank() || isNegatedNonPaymentHypothetical(text)) return false
        val hasCondition = HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) || HYPOTHETICAL_HINDI.any { text.contains(it) }
        val hasRateOrInterest = text.contains("%") || looksLikeInterestQuery(text) || EntityExtractor.mentionsRateWord(text)
        return hasCondition && hasRateOrInterest && RATE_COMPARISON_CUE.containsMatchIn(text)
    }

    fun isCloseLoanRequest(text: String): Boolean {
        if (text.isBlank() || isQuestionOrInterrogative(text) || looksLikeHypotheticalRepayment(text)) return false
        return CLOSE_LOAN_CUE.containsMatchIn(text)
    }

    fun looksLikeExplicitRepaymentStatement(text: String): Boolean {
        if (text.isBlank() || looksLikeHypotheticalRepayment(text) || isNegatedNonPaymentStatement(text) ||
            isOutstandingObligationStatement(text) || isSpeakerBorrowedStatement(text)
        ) return false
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
        if (text.isBlank() || looksLikeExplicitRepaymentStatement(text) || isNegatedNonPaymentStatement(text) ||
            isOutstandingObligationStatement(text) || isQuestionOrInterrogative(text)
        ) return false
        if (looksLikeInterestQuery(text) || looksLikeBalanceQuery(text) || looksLikeLoanDetailsQuery(text) || looksLikeRepaymentHistoryQuery(text)) return false
        return FUTURE_REPAY_PROMISE_ENGLISH.containsMatchIn(text) ||
            FUTURE_REPAY_PROMISE_HINGLISH.containsMatchIn(text) ||
            FUTURE_REPAY_PROMISE_HINDI.containsMatchIn(text)
    }

    fun hasNewLoanCue(text: String): Boolean =
        text.isNotBlank() && (NEW_LOAN_CUE.containsMatchIn(text) || NEW_LOAN_HINDI.any { text.contains(it) })

    fun looksLikeEditRequest(text: String): Boolean {
        if (text.isBlank() || hasNewLoanCue(text) || isHypotheticalRateComparison(text)) return false
        if (looksLikeExplicitRepaymentStatement(text) && !EDIT_TERM_OVERRIDE_CUE.containsMatchIn(text)) return false
        return EDIT_CUE.containsMatchIn(text) || EDIT_HINDI_CUE.containsMatchIn(text)
    }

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
