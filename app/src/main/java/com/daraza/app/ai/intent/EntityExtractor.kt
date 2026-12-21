package com.daraza.app.ai.intent

import com.daraza.app.ai.query.InterestUnit
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * Stateless, deterministic Kotlin extractor for spoken/typed financial utterances across English, Hindi (Devanagari),
 * and Hinglish. Performs zero database access and zero network/LLM calls.
 */
object EntityExtractor {
    data class TextDateHit(val start: Int, val end: Int, val date: LocalDate)

    data class LoanClauseDraft(
        val borrowerName: String,
        val principalPaise: Long,
        val rate: String?,
        val ratePeriod: InterestRatePeriod?,
        val interestType: InterestCalculationType?,
        val compounding: CompoundingFrequency?,
        val loanType: LoanType?,
        val maturityDate: LocalDate?,
        val lendingDate: LocalDate?,
    )

    data class RepaymentClauseDraft(
        val borrowerName: String,
        val amountPaise: Long,
        val paymentDate: LocalDate?,
    )

    /** Snapshot of deterministically extracted values for a single user utterance. */
    data class ExtractedEntities(
        val borrowerSurfaceName: String?,
        val subjectSurfaceName: String?,
        val amountPaise: Long?,
        val rate: String?,
        val ratePeriod: InterestRatePeriod?,
        val interestType: InterestCalculationType?,
        val compounding: CompoundingFrequency?,
        val loanType: LoanType?,
        val principalBasis: InterestPrincipalBasis?,
        val dates: List<TextDateHit>,
        val dueDate: LocalDate?,
        val returnDate: LocalDate?,
        val earningUnit: InterestUnit?,
        val hasDateOrDurationCue: Boolean,
        val hasVagueMonth: Boolean,
        val rateOrDateOnly: Boolean,
    )

    fun extractAll(
        rawText: String,
        today: LocalDate,
        priorUserText: String = "",
        dueBaseDate: LocalDate = today,
    ): ExtractedEntities {
        val ratePair = extractRateFromText(rawText)
        val dates = findAllTextDateHits(rawText, today, priorUserText)
        val dueDate = extractLoanDueDateFromText(rawText, dueBaseDate, today)
        return ExtractedEntities(
            borrowerSurfaceName = extractBorrowerNameFromLoanText(rawText),
            subjectSurfaceName = extractSubjectNameFromStatement(rawText),
            amountPaise = if (userTextContainsRateOrDateOnly(rawText)) null else extractExplicitRupeesPaise(rawText),
            rate = ratePair?.first,
            ratePeriod = ratePair?.second ?: parseRatePeriodOnlyFromText(rawText),
            interestType = parseInterestTypeFromText(rawText),
            compounding = parseCompoundingFromText(rawText),
            loanType = if (dueDate != null) LoanType.FIXED_TERM else parseLoanTypeFromText(rawText),
            principalBasis = parsePrincipalBasisFromText(rawText),
            dates = dates,
            dueDate = dueDate,
            returnDate = resolveExplicitReturnDateFromText(rawText, today, priorUserText),
            earningUnit = rateUnitIn(rawText),
            hasDateOrDurationCue = hasExplicitDateOrDurationCue(rawText),
            hasVagueMonth = hasVagueMonthWithoutDay(rawText),
            rateOrDateOnly = userTextContainsRateOrDateOnly(rawText),
        )
    }

    fun normalizeDigits(s: String): String {
        if (s.none { it in '०'..'९' }) return s
        val out = StringBuilder(s.length)
        for (ch in s) out.append(if (ch in '०'..'९') ('0'.code + (ch.code - '०'.code)).toChar() else ch)
        return out.toString()
    }

    /** "Maine Riya" is the speaker plus the name; only "Riya" is the borrower. */
    fun stripSpeakerWords(name: String): String {
        val words = name.trim().split(Regex("\\s+")).dropWhile { it.lowercase() in SPEAKER_WORDS }
        return words.joinToString(" ").ifBlank { name.trim() }
    }

    fun extractBorrowerNameFromLoanText(text: String): String? {
        for (m in BORROWER_FROM_LOAN_TEXT.findAll(text)) {
            val raw = m.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: continue
            val clean = raw.trim().split(Regex("\\s+"))
                .dropWhile { val l = it.lowercase(); l in SPEAKER_WORDS || l in NON_BORROWER_WORDS }
                .takeWhile { val l = it.lowercase(); l !in NON_BORROWER_WORDS && l !in SPEAKER_WORDS }
                .joinToString(" ")
            if (clean.length >= 2) return clean
        }
        return null
    }

    fun extractSubjectNameFromStatement(text: String): String? {
        for (m in SUBJECT_NAME_IN_STATEMENT.findAll(text)) {
            val raw = (1 until m.groupValues.size).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotBlank() } } ?: continue
            val lower = raw.trim().lowercase()
            if (lower.length >= 2 && lower !in NON_BORROWER_WORDS && lower !in SPEAKER_WORDS &&
                lower !in setOf("who", "what", "when", "which", "how", "total", "loan", "anyone", "someone", "everyone", "will", "would", "can", "should", "please", "suppose", "spose")
            ) {
                return raw.trim()
            }
        }
        return null
    }

    fun extractExplicitRupeesPaise(rawText: String): Long? {
        val text = normalizeDateText(rawText)
        if (text.isBlank()) return null
        if (detectUnsupportedCurrency(text) != null) return null
        // Strip rate expressions (including "2 रुपये सैकड़ा पर" / "12% हर 3 महीने") before scanning money amounts.
        val moneyText = text.replace(RATE_EXTRACT_REGEX, " ")
        LAKH_UNIT_AMOUNT.find(moneyText)?.groupValues?.getOrNull(1)?.let { raw ->
            val bd = raw.replace(",", "").toBigDecimalOrNull() ?: return@let
            val paise = runCatching { bd.multiply(BigDecimal(10_000_000)).toLong() }.getOrNull()
            if (paise != null && paise > 0) return paise
        }
        THOUSAND_UNIT_AMOUNT.find(moneyText)?.groupValues?.getOrNull(1)?.let { raw ->
            val bd = raw.replace(",", "").toBigDecimalOrNull() ?: return@let
            val paise = runCatching { bd.multiply(BigDecimal(100_000)).toLong() }.getOrNull()
            if (paise != null && paise > 0) return paise
        }
        CURRENCY_AMOUNT_PREFIX.find(moneyText)?.groupValues?.getOrNull(1)?.let { raw ->
            toPaise(raw)?.let { return it }
        }
        CURRENCY_AMOUNT_SUFFIX.find(moneyText)?.groupValues?.getOrNull(1)?.let { raw ->
            toPaise(raw)?.let { return it }
        }
        val lower = moneyText.lowercase()
        WORD_AMOUNT_ENTRIES.firstOrNull { lower.contains(it.key) }?.value?.let { rupees ->
            return rupees * 100L
        }
        val stripped = moneyText
            .replace(ISO_DATE_IN_TEXT, " ")
            .replace(DMY_NUMERIC_IN_TEXT, " ")
            .replace(MONTH_YEAR_IN_TEXT, " ")
            .replace(MONTH_DAY_YEAR_IN_TEXT, " ")
            .replace(HINDI_MONTH_YEAR_IN_TEXT, " ")
            .replace(DAY_MONTH_WITHOUT_YEAR_IN_TEXT, " ")
            .replace(MONTH_DAY_WITHOUT_YEAR_IN_TEXT, " ")
            .replace(HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT, " ")
            .replace(HINDI_MONTH_DAY_WITHOUT_YEAR_IN_TEXT, " ")
            .replace(MONTH_WITHOUT_YEAR_IN_TEXT, " ")
            .replace(RELATIVE_DURATION_IN_TEXT, " ")
            .replace(DURATION_LATER_IN_TEXT, " ")
            .replace(HINDI_RELATIVE_DURATION_IN_TEXT, " ")
            .replace(ANY_DURATION_TOKEN, " ")
            .replace(PERCENT_TOKEN, " ")
        if (STANDALONE_NUMBER.matches(stripped)) {
            return toPaise(stripped.trim())
        }
        val candidate = NUMBER_TOKEN.findAll(stripped).mapNotNull { m ->
            val raw = m.groupValues[1].replace(",", "")
            val bd = raw.toBigDecimalOrNull() ?: return@mapNotNull null
            val longVal = bd.toLong()
            // Avoid confusing bare years/day numbers with money when they weren't currency-tagged.
            if (longVal in 2020L..2040L && text.contains(MONTH_WITHOUT_YEAR_IN_TEXT)) return@mapNotNull null
            if (longVal < 1L) return@mapNotNull null
            runCatching { bd.multiply(BigDecimal(100)).toLong() }.getOrNull()
        }.firstOrNull()
        return candidate?.takeIf { it > 0 }
    }

    fun hasNumericCueForAmount(text: String): Boolean = extractExplicitRupeesPaise(text) != null

    fun extractMultipleLoanClauses(rawText: String, today: LocalDate): List<LoanClauseDraft> {
        if (rawText.isBlank()) return emptyList()
        val parts = MULTI_LOAN_SPLIT_REGEX.split(rawText.trim()).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return emptyList()
        if (!GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(parts.first())) return emptyList()
        val drafts = mutableListOf<LoanClauseDraft>()
        for (part in parts) {
            if (!isStandaloneOrEllipticalLoanClause(part, allowElliptical = drafts.isNotEmpty())) return emptyList()
            val borrower = extractBorrowerNameFromLoanText(part)
                ?: (if (drafts.isNotEmpty()) extractLeadingEllipticalLoanBorrower(part) else null)
                ?: return emptyList()
            val amount = (if (userTextContainsRateOrDateOnly(part)) null else extractExplicitRupeesPaise(part))
                ?: return emptyList()
            if (amount <= 0L) return emptyList()
            val ratePair = extractRateFromText(part)
            val pastHit = findAllTextDateHits(part, today).firstOrNull { !it.date.isAfter(today) }?.date
            val baseDate = pastHit ?: today
            val due = extractLoanDueDateFromText(part, baseDate, today)
            val lType = if (due != null) LoanType.FIXED_TERM else parseLoanTypeFromText(part)
            drafts += LoanClauseDraft(
                borrowerName = stripSpeakerWords(borrower),
                principalPaise = amount,
                rate = ratePair?.first,
                ratePeriod = ratePair?.second ?: parseRatePeriodOnlyFromText(part),
                interestType = parseInterestTypeFromText(part),
                compounding = parseExplicitCompoundingInStatement(part),
                loanType = lType,
                maturityDate = due,
                lendingDate = pastHit,
            )
        }
        val distinct = drafts.map { it.borrowerName.trim().lowercase() to it.principalPaise }.distinct()
        return if (distinct.size >= 2) drafts else emptyList()
    }

    private fun isStandaloneOrEllipticalLoanClause(clause: String, allowElliptical: Boolean): Boolean {
        if (GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(clause)) return true
        if (!allowElliptical) return false
        if (GrammaticalRoleAnalyzer.isQuestionOrInterrogative(clause) ||
            GrammaticalRoleAnalyzer.containsPersonPronoun(clause) ||
            GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(clause) ||
            GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(clause) ||
            GrammaticalRoleAnalyzer.isFutureRepaymentPromise(clause) ||
            GrammaticalRoleAnalyzer.looksLikeEditRequest(clause)
        ) return false
        val hasAmt = !userTextContainsRateOrDateOnly(clause) && extractExplicitRupeesPaise(clause) != null
        val hasTerms = extractRateFromText(clause) != null || parseLoanTypeFromText(clause) != null || parseInterestTypeFromText(clause) != null
        return hasAmt && hasTerms
    }

    private fun extractLeadingEllipticalLoanBorrower(clause: String): String? {
        val m = LEADING_ELLIPTICAL_BORROWER.find(clause.trim()) ?: return null
        val raw = m.groupValues[1].trim()
        val words = raw.split(Regex("\\s+"))
            .takeWhile { val l = it.lowercase(); l !in NON_BORROWER_WORDS && l !in SPEAKER_WORDS }
        val joined = words.joinToString(" ")
        return joined.takeIf { it.length >= 2 }
    }

    fun userTextContainsRateOrDateOnly(text: String): Boolean {
        if (text.isBlank()) return false
        return extractExplicitRupeesPaise(text) == null
    }

    fun extractMultipleRepaymentClauses(rawText: String, today: LocalDate): List<RepaymentClauseDraft> {
        if (rawText.isBlank()) return emptyList()
        val parts = MULTI_LOAN_SPLIT_REGEX.split(rawText.trim()).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return emptyList()
        val drafts = mutableListOf<RepaymentClauseDraft>()
        for (part in parts) {
            if (GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(part) ||
                GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(part) ||
                GrammaticalRoleAnalyzer.isFutureRepaymentPromise(part) ||
                !GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(part)
            ) return emptyList()
            val rawSubject = extractSubjectNameFromStatement(part) ?: return emptyList()
            val borrower = stripSpeakerWords(rawSubject)
            if (borrower.length < 2 || borrower.lowercase() in NON_BORROWER_WORDS) return emptyList()
            val amount = (if (userTextContainsRateOrDateOnly(part)) null else extractExplicitRupeesPaise(part))
                ?: return emptyList()
            if (amount <= 0L) return emptyList()
            val futureHit = resolveUnambiguousFutureDateFromText(part, today)
            val payDate = futureHit ?: resolveExplicitPastOrTodayDateFromText(part, today, "")
            drafts += RepaymentClauseDraft(
                borrowerName = borrower,
                amountPaise = amount,
                paymentDate = payDate,
            )
        }
        val distinct = drafts.distinctBy { "${it.borrowerName.trim().lowercase()}|${it.amountPaise}|${it.paymentDate}" }
        return if (distinct.size >= 2) drafts else emptyList()
    }

    /** Returns the explicit target rate (and optional period) for rate-change phrasing like `"2% se 1.5%"` or `"2% ki jagah 1%"`. */
    fun extractRateChangeTarget(rawText: String): Pair<String, InterestRatePeriod?>? {
        val text = normalizeDateText(rawText)
        val cm = RATE_CHANGE_TARGET_REGEX.find(text) ?: return null
        val rawTarget = cm.groupValues[1].trim()
        val targetRate = (rawTarget.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()
            ?: RATE_WORD_NUMBER_MAP[rawTarget.lowercase()]
            ?: RATE_WORD_NUMBER_MAP[rawTarget])
            ?: return null
        val periodAfter = periodFromToken(cm.groupValues.getOrNull(2).orEmpty().lowercase())
            ?: periodBeforeIndex(text, cm.range.first)
        return targetRate to periodAfter
    }

    fun hasCurrencyCue(rawText: String): Boolean {
        val text = normalizeHindiSurfaceChars(rawText)
        return CURRENCY_AMOUNT_PREFIX.containsMatchIn(text) ||
            CURRENCY_AMOUNT_SUFFIX.containsMatchIn(text) ||
            LAKH_UNIT_AMOUNT.containsMatchIn(text) ||
            THOUSAND_UNIT_AMOUNT.containsMatchIn(text)
    }

    /**
     * Parses a short reply specifically answering "What interest rate should I use...?"
     * (e.g. `"6"`, `"2.5"`, `"0"`, `"6 monthly"`, `"6 per year"`, `"छह"`, `"साढ़े तीन"`),
     * ensuring bare digits are treated as a percentage rate rather than a rupee principal.
     */
    fun extractBareRateReply(rawText: String): Pair<String, InterestRatePeriod?>? {
        if (rawText.isBlank()) return null
        extractRateFromText(rawText)?.let { return it }
        if (hasCurrencyCue(rawText)) return null
        val text = normalizeHindiSurfaceChars(normalizeDigits(rawText)).trim()
        val m = BARE_RATE_REPLY_REGEX.matchEntire(text)
        if (m != null) {
            val rawNum = m.groupValues[1].trim()
            val num = rawNum.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: return null
            val period = periodFromToken(m.groupValues[2].lowercase())
            return num to period
        }
        val wordsMatch = BARE_RATE_WORD_REPLY_REGEX.matchEntire(text) ?: return null
        val rawWord = wordsMatch.groupValues[1].trim()
        val mapped = RATE_WORD_NUMBER_MAP[rawWord.lowercase()] ?: RATE_WORD_NUMBER_MAP[rawWord] ?: return null
        val period = periodFromToken(wordsMatch.groupValues[2].lowercase())
        return mapped to period
    }

    fun extractRateFromText(rawText: String): Pair<String, InterestRatePeriod?>? {
        extractRateChangeTarget(rawText)?.let { return it }
        val text = normalizeDateText(rawText)
        val m = RATE_EXTRACT_REGEX.find(text)
        if (m == null) {
            return if (mentionsNoInterest(text)) "0" to null else null
        }
        val rawRate = m.groupValues[1].trim()
        val rate = (rawRate.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()
            ?: RATE_WORD_NUMBER_MAP[rawRate.lowercase()]
            ?: RATE_WORD_NUMBER_MAP[rawRate])
            ?: return null
        val pToken = (m.groupValues[2].ifBlank { m.groupValues[3] }).lowercase()
        val period = periodFromToken(pToken) ?: periodBeforeIndex(text, m.range.first)
        return rate to period
    }

    private fun periodFromToken(pToken: String): InterestRatePeriod? = when {
        pToken.isBlank() -> null
        pToken.contains("quarter") || pToken.contains("तिमाही") || QUART_3_MONTH_TOKEN.containsMatchIn(pToken) -> InterestRatePeriod.QUARTERLY
        pToken.contains("half") || pToken.contains("छमाही") || HALF_6_MONTH_TOKEN.containsMatchIn(pToken) -> InterestRatePeriod.HALF_YEARLY
        pToken.contains("day") || pToken.contains("roz") || pToken.contains("din") ||
            pToken.contains("दिन") || pToken.contains("दैनिक") || pToken.contains("रोज") -> InterestRatePeriod.DAILY
        pToken.contains("week") || pToken.contains("haft") ||
            pToken.contains("सप्ताह") || pToken.contains("साप्ताहिक") || pToken.contains("हफ्त") -> InterestRatePeriod.WEEKLY
        pToken.contains("month") || pToken.contains("mahin") ||
            pToken.contains("माह") || pToken.contains("महीन") || pToken.contains("मासिक") -> InterestRatePeriod.MONTHLY
        pToken.contains("year") || pToken.contains("annu") || pToken.startsWith("p") ||
            pToken.contains("saal") || pToken.contains("वर्ष") || pToken.contains("वार्षिक") ||
            pToken.contains("साल") -> InterestRatePeriod.YEARLY
        else -> null
    }

    private fun periodBeforeIndex(text: String, matchStart: Int): InterestRatePeriod? {
        if (matchStart <= 0) return null
        val prefix = text.substring(0, matchStart)
        val hit = PERIOD_BEFORE_RATE_REGEX.find(prefix)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
        return periodFromToken(hit)
    }

    /** Resolves future-oriented relative durations in queries (e.g. "agle 3 mahine", "next 3 months", "अगले 3 महीने"). */
    fun resolveFutureRelativeDurationDate(rawText: String, today: LocalDate): LocalDate? {
        val norm = normalizeHindiSurfaceChars(normalizeDigits(rawText)).replace(EVERY_DURATION_RATE_CUE, " ")
        if (norm.isBlank() || PAST_DURATION_EXCLUSION.containsMatchIn(norm)) return null
        FUTURE_QUERY_DURATION_PREFIX.find(norm)?.let { m ->
            return addDuration(today, parseDurationCount(m.groupValues[1]), m.groupValues[2])
        }
        FUTURE_QUERY_DURATION_SUFFIX.find(norm)?.let { m ->
            return addDuration(today, parseDurationCount(m.groupValues[1]), m.groupValues[2])
        }
        return null
    }

    fun mentionsFullPayoff(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        return FULL_PAYOFF_CUE.containsMatchIn(rawText) || FULL_PAYOFF_HINDI_CUE.any { rawText.contains(it) }
    }

    fun extractSameDayRepeatCount(rawText: String): Int? {
        if (rawText.isBlank()) return null
        if (REPEAT_THREE_CUE.containsMatchIn(rawText)) return 3
        if (REPEAT_TWO_CUE.containsMatchIn(rawText)) return 2
        return null
    }

    /**
     * True when [rawText] mentions a decimal or spoken number matching [rateStr] (e.g. `4` / `चार` / `four`),
     * preventing small models from injecting hallucinated prompt example rates like `18`.
     */
    fun mentionsNoInterest(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        return NO_INTEREST_EN_CUE.containsMatchIn(rawText) || NO_INTEREST_HINDI_CUE.any { rawText.contains(it) }
    }

    fun textMentionsRateValue(rawText: String, rateStr: String): Boolean {
        val target = rateStr.trim().toBigDecimalOrNull() ?: return false
        if (target.compareTo(BigDecimal.ZERO) == 0 && mentionsNoInterest(rawText)) return true
        val norm = normalizeDigits(normalizeHindiSurfaceChars(rawText))
        if (NUMBER_TOKEN.findAll(norm).any { m ->
                m.groupValues[1].replace(",", "").toBigDecimalOrNull()?.compareTo(target) == 0
            }
        ) return true
        return RATE_WORD_IN_TEXT.findAll(norm).any { m ->
            val mapped = RATE_WORD_NUMBER_MAP[m.value.lowercase()] ?: RATE_WORD_NUMBER_MAP[m.value]
            mapped?.toBigDecimalOrNull()?.compareTo(target) == 0
        }
    }

    fun parseRatePeriodOnlyFromText(rawText: String): InterestRatePeriod? {
        if (rawText.isBlank()) return null
        val text = normalizeHindiSurfaceChars(rawText)
        val trimmed = text.trim().lowercase()
        if (trimmed.split(Regex("\\s+")).size > 4 && !trimmed.contains("per ") && !trimmed.contains("hisaab")) return null
        return when {
            trimmed.contains("quarterly") || text.contains("तिमाही") || QUART_3_MONTH_TOKEN.containsMatchIn(trimmed) -> InterestRatePeriod.QUARTERLY
            trimmed.contains("half-yearly") || trimmed.contains("half yearly") || text.contains("छमाही") || HALF_6_MONTH_TOKEN.containsMatchIn(trimmed) -> InterestRatePeriod.HALF_YEARLY
            trimmed.contains("per month") || trimmed == "monthly" || trimmed == "month" || text.contains("प्रति माह") || trimmed.contains("mahin") || text.contains("मासिक") || text.contains("महीन") || text.trim() == "माह" -> InterestRatePeriod.MONTHLY
            trimmed.contains("per year") || trimmed.contains("per annum") || trimmed == "p.a." || trimmed == "yearly" || trimmed == "annually" || trimmed == "year" || text.contains("प्रति वर्ष") || trimmed.contains("saal") || text.contains("सालाना") || text.contains("वार्षिक") || text.contains("साल") || text.contains("वर्ष") -> InterestRatePeriod.YEARLY
            trimmed.contains("per week") || trimmed == "weekly" || trimmed == "week" || text.contains("प्रति सप्ताह") || trimmed.contains("haft") || text.contains("साप्ताहिक") || text.contains("सप्ताह") || text.contains("हफ्त") -> InterestRatePeriod.WEEKLY
            trimmed.contains("per day") || trimmed == "daily" || trimmed == "day" || text.contains("प्रति दिन") || trimmed.contains("roz") || trimmed.contains("din ka") || text.contains("दैनिक") || text.contains("रोज") || text.contains("दिन का") -> InterestRatePeriod.DAILY
            else -> null
        }
    }

    fun parseInterestTypeFromText(text: String): InterestCalculationType? = when {
        text.isBlank() -> null
        COMPOUND_CUE.containsMatchIn(text) && !SIMPLE_CUE.containsMatchIn(text) -> InterestCalculationType.COMPOUND
        SIMPLE_CUE.containsMatchIn(text) && !COMPOUND_CUE.containsMatchIn(text) -> InterestCalculationType.SIMPLE
        else -> null
    }

    fun parseCompoundingFromText(text: String): CompoundingFrequency? {
        if (text.isBlank()) return null
        val lower = text.lowercase()
        return when {
            lower.contains("daily") || text.contains("दैनिक") -> CompoundingFrequency.DAILY
            lower.contains("weekly") || text.contains("साप्ताहिक") -> CompoundingFrequency.WEEKLY
            lower.contains("half-yearly") || lower.contains("half yearly") || text.contains("छमाही") -> CompoundingFrequency.HALF_YEARLY
            lower.contains("quarterly") || text.contains("तिमाही") -> CompoundingFrequency.QUARTERLY
            lower.contains("monthly") || text.contains("मासिक") -> CompoundingFrequency.MONTHLY
            lower.contains("yearly") || lower.contains("annually") || text.contains("वार्षिक") -> CompoundingFrequency.YEARLY
            else -> null
        }
    }

    /** Parses compounding frequency while ignoring frequency words that belong inside the quoted rate phrase (e.g. "3% monthly"). */
    fun parseExplicitCompoundingInStatement(text: String): CompoundingFrequency? {
        if (text.isBlank()) return null
        val withoutRate = normalizeDigits(text).replace(RATE_EXTRACT_REGEX, " ")
        return parseCompoundingFromText(withoutRate)
    }

    fun containsOpenEndedCue(text: String): Boolean =
        text.isNotBlank() && (OPEN_ENDED_TEXT_CUE.containsMatchIn(text) || OPEN_ENDED_HINDI.any { text.contains(it) })

    fun containsFixedTermCue(rawText: String): Boolean {
        val text = normalizeHindiSurfaceChars(rawText)
        return text.isNotBlank() && (FIXED_TERM_TEXT_CUE.containsMatchIn(text) || FIXED_TERM_HINDI_CUE.containsMatchIn(text))
    }

    fun parseLoanTypeFromText(text: String): LoanType? {
        if (text.isBlank()) return null
        val hasOpen = containsOpenEndedCue(text)
        val hasFixed = containsFixedTermCue(text)
        return when {
            hasOpen && !hasFixed -> LoanType.OPEN_ENDED
            hasFixed && !hasOpen -> LoanType.FIXED_TERM
            else -> null
        }
    }

    fun parsePrincipalBasisFromText(text: String, allowPayoffPhrase: Boolean = false): InterestPrincipalBasis? {
        if (text.isBlank()) return null
        // "पूरा पैसे लौटा दिए" / "returned full money" is a full loan payoff, not choosing an ongoing-interest basis,
        // unless the caller already confirmed the user is answering a remaining-vs-full basis clarification question.
        if (!allowPayoffPhrase && mentionsFullPayoff(text) && !PRINCIPAL_BASIS_CONTEXT_CUE.containsMatchIn(text)) return null
        if (FULL_BASIS_CUE.containsMatchIn(text) || FULL_BASIS_HINDI.any { text.contains(it) }) {
            return InterestPrincipalBasis.FULL_PRINCIPAL
        }
        if (REMAINING_BASIS_CUE.containsMatchIn(text) || REMAINING_BASIS_HINDI.any { text.contains(it) }) {
            return InterestPrincipalBasis.REMAINING_PRINCIPAL
        }
        return null
    }

    /** Picks the earning run-rate unit mentioned first, so "per day ... per year" answers the first. */
    fun rateUnitIn(rawText: String): InterestUnit? {
        if (rawText.isBlank()) return null
        val text = normalizeHindiSurfaceChars(rawText)
        val hits = buildList {
            RATE_DAY.find(text)?.let { add(it.range.first to InterestUnit.DAY) }
            RATE_WEEK.find(text)?.let { add(it.range.first to InterestUnit.WEEK) }
            RATE_MONTH.find(text)?.let { add(it.range.first to InterestUnit.MONTH) }
            RATE_YEAR.find(text)?.let { add(it.range.first to InterestUnit.YEAR) }
            RATE_DAY_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.DAY) }
            RATE_WEEK_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.WEEK) }
            RATE_MONTH_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.MONTH) }
            RATE_YEAR_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.YEAR) }
        }
        return hits.minByOrNull { it.first }?.second
    }

    fun looksLikeEarningQuery(text: String): Boolean =
        text.isNotBlank() && (EARNING_CUE.containsMatchIn(text) || EARNING_HINDI.any { text.contains(it) })

    fun mentionsRateWord(rawText: String): Boolean {
        val text = normalizeHindiSurfaceChars(rawText)
        return text.isNotBlank() && (RATE_WORD.containsMatchIn(text) || RATE_WORD_HINDI.any { text.contains(it) })
    }

    /** True when [rawText] explicitly mentions any rate period (e.g. "per month", "हर महीने", "रोज़", "yearly"). */
    fun mentionsAnyRatePeriod(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        val text = normalizeDateText(rawText)
        return extractRateFromText(text)?.second != null ||
            parseRatePeriodOnlyFromText(text) != null ||
            rateUnitIn(text) != null
    }

    fun containsMonthWithoutYear(text: String): Boolean = MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text)

    fun hasStandaloneDuration(text: String): Boolean = STANDALONE_DURATION.containsMatchIn(text)

    fun resolveFutureYearForMonthDay(month: Int, day: Int, today: LocalDate, priorUserText: String): Int {
        val inheritedYear = YEAR_IN_TEXT.find(normalizeDigits(priorUserText))?.value?.toIntOrNull()
        if (inheritedYear != null) return inheritedYear
        val candidate = runCatching { LocalDate.of(today.year, month, day) }.getOrNull()
        return if (candidate != null && !candidate.isBefore(today)) today.year else today.year + 1
    }

    fun findAllTextDateHits(rawText: String, today: LocalDate, priorUserText: String = ""): List<TextDateHit> {
        val userText = normalizeDateText(rawText)
        if (userText.isBlank()) return emptyList()
        val specific = mutableListOf<TextDateHit>()

        ISO_DATE_IN_TEXT.findAll(userText).forEach { m ->
            runCatching { LocalDate.parse(m.value) }.getOrNull()?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        DMY_NUMERIC_IN_TEXT.findAll(userText).forEach { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val year = m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it }
            if (day != null && month != null && year != null) {
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        MONTH_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            val rawDay = m.groupValues[1]
            val day = parseDayToken(rawDay, prefix = userText.substring(0, m.range.first))
            val month = parseMonthName(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && year != null) {
                val d = when {
                    rawDay.isNotBlank() && day != null -> runCatching { LocalDate.of(year, month, day) }.getOrNull()
                    rawDay.isBlank() -> runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
                    else -> null
                }
                if (d != null) specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        MONTH_DAY_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            val month = parseMonthName(m.groupValues[1]) ?: parseHindiMonthName(m.groupValues[1])
            val day = parseDayToken(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && day != null && year != null) {
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        HINDI_MONTH_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            val rawDay = m.groupValues[1]
            val day = parseDayToken(rawDay)
            val month = parseHindiMonthName(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && year != null) {
                val d = when {
                    rawDay.isNotBlank() && day != null -> runCatching { LocalDate.of(year, month, day) }.getOrNull()
                    rawDay.isBlank() -> runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
                    else -> null
                }
                if (d != null) specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        DAY_MONTH_WITHOUT_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val rawMonth = m.groupValues[2]
            if (isModalMay(rawMonth, userText, m.range.last + 1)) return@forEach
            val day = parseDayToken(m.groupValues[1], prefix = userText.substring(0, m.range.first))
            val month = parseMonthName(rawMonth)
            if (day != null && month != null) {
                val year = resolveFutureYearForMonthDay(month, day, today, priorUserText)
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        MONTH_DAY_WITHOUT_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val rawMonth = m.groupValues[1]
            if (isModalMay(rawMonth, userText, m.range.last + 1)) return@forEach
            val month = parseMonthName(rawMonth) ?: parseHindiMonthName(rawMonth)
            val day = parseDayToken(m.groupValues[2])
            if (month != null && day != null) {
                val year = resolveFutureYearForMonthDay(month, day, today, priorUserText)
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val day = parseDayToken(m.groupValues[1])
            val month = parseHindiMonthName(m.groupValues[2])
            if (day != null && month != null) {
                val year = resolveFutureYearForMonthDay(month, day, today, priorUserText)
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        HINDI_MONTH_DAY_WITHOUT_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val month = parseHindiMonthName(m.groupValues[1])
            val day = parseDayToken(m.groupValues[2])
            if (month != null && day != null) {
                val year = resolveFutureYearForMonthDay(month, day, today, priorUserText)
                runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        MONTH_WITHOUT_YEAR_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val rawMonth = m.groupValues[1].ifBlank { m.groupValues[2] }
            if (isModalMay(rawMonth, userText, m.range.last + 1)) return@forEach
            val month = parseMonthName(rawMonth) ?: parseHindiMonthName(rawMonth)
            if (month != null) {
                val inheritedYear = YEAR_IN_TEXT.find(normalizeDigits(priorUserText))?.value?.toIntOrNull()
                val year = inheritedYear ?: run {
                    val candidate = YearMonth.of(today.year, month).atEndOfMonth()
                    if (!candidate.isBefore(today)) today.year else today.year + 1
                }
                runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()?.let { d ->
                    specific += TextDateHit(m.range.first, m.range.last + 1, d)
                }
            }
        }
        REL_DAY_THEN_MONTH_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val rawDay = listOf(1, 2, 3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } } ?: return@forEach
            val relMonth = m.groupValues[4]
            resolveRelativeMonthDate(today, relMonth, rawDay)?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        REL_MONTH_THEN_DAY_IN_TEXT.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            val relMonth = m.groupValues[1]
            val rawDay = m.groupValues[2]
            resolveRelativeMonthDate(today, relMonth, rawDay)?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        NEXT_WEEK_CUE.findAll(userText).forEach { m ->
            if (specific.none { m.range.first < it.end && m.range.last + 1 > it.start }) {
                specific += TextDateHit(m.range.first, m.range.last + 1, today.plusWeeks(1))
            }
        }
        NEXT_WEEK_HINDI.forEach { token ->
            var start = 0
            while (true) {
                val idx = userText.indexOf(token, start)
                if (idx < 0) break
                val end = idx + token.length
                if (specific.none { idx < it.end && end > it.start }) {
                    specific += TextDateHit(idx, end, today.plusWeeks(1))
                }
                start = end
            }
        }
        NEXT_MONTH_CUE.findAll(userText).forEach { m ->
            if (specific.any { m.range.first < it.end && m.range.last + 1 > it.start }) return@forEach
            specific += TextDateHit(m.range.first, m.range.last + 1, today.plusMonths(1))
        }
        NEXT_MONTH_HINDI.forEach { token ->
            var start = 0
            while (true) {
                val idx = userText.indexOf(token, start)
                if (idx < 0) break
                val end = idx + token.length
                if (specific.none { idx < it.end && end > it.start }) {
                    specific += TextDateHit(idx, end, today.plusMonths(1))
                }
                start = end
            }
        }
        RELATIVE_DURATION_IN_TEXT.findAll(userText).forEach { m ->
            addDuration(today, parseDurationCount(m.groupValues[1]), m.groupValues[2])?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        DURATION_LATER_IN_TEXT.findAll(userText).forEach { m ->
            addDuration(today, parseDurationCount(m.groupValues[1]), m.groupValues[2])?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        HINDI_RELATIVE_DURATION_IN_TEXT.findAll(userText).forEach { m ->
            addDuration(today, parseDurationCount(m.groupValues[1]), m.groupValues[2])?.let { d ->
                specific += TextDateHit(m.range.first, m.range.last + 1, d)
            }
        }
        FUTURE_ONLY_RELATIVE_EN_CUE.findAll(userText).forEach { m ->
            if (specific.none { m.range.first < it.end && m.range.last + 1 > it.start }) {
                specific += TextDateHit(m.range.first, m.range.last + 1, today.plusDays(1))
            }
        }
        DAY_AFTER_TOMORROW_CUE.findAll(userText).forEach { m ->
            if (specific.none { m.range.first < it.end && m.range.last + 1 > it.start }) {
                specific += TextDateHit(m.range.first, m.range.last + 1, today.plusDays(2))
            }
        }
        DAY_AFTER_TOMORROW_HINDI.forEach { token ->
            var start = 0
            while (true) {
                val idx = userText.indexOf(token, start)
                if (idx < 0) break
                val end = idx + token.length
                if (specific.none { idx < it.end && end > it.start }) {
                    specific += TextDateHit(idx, end, today.plusDays(2))
                }
                start = end
            }
        }
        NEXT_YEAR_CUE.find(userText)?.let { m ->
            specific += TextDateHit(m.range.first, m.range.last + 1, today.plusYears(1))
        }
        return specific.sortedBy { it.start }
    }

    fun resolveTextDate(userText: String, today: LocalDate, priorUserText: String = ""): LocalDate? =
        findAllTextDateHits(userText, today, priorUserText).firstOrNull()?.date

    fun extractLoanDueDateFromText(userText: String, baseDate: LocalDate, today: LocalDate): LocalDate? {
        // Strip recurring rate/compounding intervals ("हर 3 महीने" / "every 3 months") so they are never treated as loan maturity.
        val norm = normalizeHindiSurfaceChars(normalizeDigits(userText))
            .replace(EVERY_DURATION_RATE_CUE, " ")
        if (norm.isBlank()) return null
        DUE_CLAUSE_CUE.find(norm)?.groupValues?.getOrNull(1)?.let { clause ->
            STANDALONE_DURATION.find(clause)?.let { dm ->
                return addDuration(baseDate, parseDurationCount(dm.groupValues[1]), dm.groupValues[2])
            }
            HINDI_RELATIVE_DURATION_IN_TEXT.find(clause)?.let { hm ->
                return addDuration(baseDate, parseDurationCount(hm.groupValues[1]), hm.groupValues[2])
            }
            if (NEXT_YEAR_CUE.containsMatchIn(clause)) return baseDate.plusYears(1)
            findAllTextDateHits(clause, today).lastOrNull { it.date.isAfter(baseDate) }?.let { return it.date }
        }
        STANDALONE_DURATION.find(norm)?.let { dm ->
            return addDuration(baseDate, parseDurationCount(dm.groupValues[1]), dm.groupValues[2])
        }
        HINDI_RELATIVE_DURATION_IN_TEXT.find(norm)?.let { hm ->
            return addDuration(baseDate, parseDurationCount(hm.groupValues[1]), hm.groupValues[2])
        }
        if (NEXT_YEAR_CUE.containsMatchIn(norm)) return baseDate.plusYears(1)
        return findAllTextDateHits(norm, today).lastOrNull { it.date.isAfter(baseDate) }?.date
    }

    /**
     * Resolves a hypothetical repayment date and an optional later projection date from natural text:
     * - "pay ₹2000 now (`अभी`), how much interest by March 17" -> `(today, 2027-03-17)`
     * - "pay ₹2000 on 15 Jan 2027, how much interest by 17 Mar 2027" -> `(2027-01-15, 2027-03-17)`
     * - "pay ₹2000 on 17 Mar 2027" -> `(2027-03-17, null)`
     */
    fun resolveWhatIfTwoDatesFromText(userText: String, today: LocalDate, priorText: String = ""): Pair<LocalDate?, LocalDate?> {
        if (userText.isBlank()) return null to null
        val targetText = GrammaticalRoleAnalyzer.positiveRepayClauseAfterContrast(userText)?.takeIf {
            findAllTextDateHits(it, today, priorText).isNotEmpty()
        } ?: userText
        val norm = normalizeDateText(targetText)
        val hasNow = PAYMENT_NOW_EN.containsMatchIn(norm) || PAYMENT_NOW_HI.containsMatchIn(norm)
        val hitObjs = findAllTextDateHits(targetText, today, priorText).sortedBy { it.start }
        val hits = hitObjs.map { it.date }.distinct().sorted()
        if (hasNow) {
            val proj = hits.firstOrNull { it.isAfter(today) }
            return today to proj
        }
        if (hits.size >= 2) {
            val pay = hits.first()
            val proj = hits.lastOrNull { it.isAfter(pay) }
            return pay to proj
        }
        if (hits.size == 1 && hits.first().isAfter(today)) {
            val only = hitObjs.first()
            val prefix = norm.substring(0, only.start.coerceIn(0, norm.length))
            val suffix = norm.substring(only.end.coerceIn(0, norm.length))
            // Single future date attached to a projection question ("... how much interest I'll gain till June 17th 2027")
            // is the projection horizon, NOT an implicit repayment date 6 months later.
            if (PROJECTION_HORIZON_BEFORE_DATE_CUE.containsMatchIn(prefix) ||
                PROJECTION_HORIZON_AFTER_DATE_HI_CUE.containsMatchIn(suffix)
            ) {
                return null to hits.first()
            }
        }
        return resolveExplicitReturnDateFromText(targetText, today, priorText) to null
    }

    fun resolveExplicitReturnDateFromText(userText: String, today: LocalDate, priorText: String): LocalDate? {
        if (userText.isBlank()) return null
        if (TODAY_CUE.containsMatchIn(userText) || TODAY_HINDI.any { userText.contains(it) }) return today
        if (DAY_AFTER_TOMORROW_CUE.containsMatchIn(userText) || DAY_AFTER_TOMORROW_HINDI.any { userText.contains(it) }) return today.plusDays(2)
        if (TOMORROW_CUE.containsMatchIn(userText) || TOMORROW_HINDI.any { userText.contains(it) }) return today.plusDays(1)
        if (NEXT_WEEK_CUE.containsMatchIn(userText) || NEXT_WEEK_HINDI.any { userText.contains(it) }) {
            return today.plusWeeks(1)
        }
        if (END_OF_NEXT_MONTH_CUE.containsMatchIn(userText) || END_OF_NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return YearMonth.from(today).plusMonths(1).atEndOfMonth()
        }
        if (END_OF_THIS_MONTH_CUE.containsMatchIn(userText) || END_OF_THIS_MONTH_HINDI.any { userText.contains(it) }) {
            return YearMonth.from(today).atEndOfMonth()
        }
        resolveTextDate(userText, today, priorText)?.let { return it }
        if (NEXT_MONTH_CUE.containsMatchIn(userText) || NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return today.plusMonths(1)
        }
        HINDI_RELATIVE_DURATION_IN_TEXT.find(userText)?.let { m ->
            val count = m.groupValues[1].toLongOrNull() ?: return null
            return when (m.groupValues[2]) {
                "दिन" -> today.plusDays(count)
                "सप्ताह", "हफ्ते", "हफ्ता" -> today.plusWeeks(count)
                "महीने", "महीना", "माह" -> today.plusMonths(count)
                "साल", "वर्ष" -> today.plusYears(count)
                else -> null
            }
        }
        return null
    }

    fun detectUnsupportedCurrency(rawText: String): String? {
        if (rawText.isBlank()) return null
        if (INR_MARKER.containsMatchIn(rawText)) return null
        FOREIGN_CURRENCY_SYMBOL.find(rawText)?.let { m ->
            return when {
                '$' in m.value -> "USD"
                '€' in m.value -> "EUR"
                '£' in m.value -> "GBP"
                '¥' in m.value -> "JPY"
                else -> m.value.uppercase()
            }
        }
        FOREIGN_CURRENCY_WORD.find(rawText)?.groupValues?.getOrNull(1)?.let { tok ->
            return tok.uppercase()
        }
        return null
    }

    fun resolveUnambiguousFutureDateFromText(userText: String, today: LocalDate, priorText: String = ""): LocalDate? {
        if (userText.isBlank()) return null
        if (TODAY_CUE.containsMatchIn(userText) || TODAY_HINDI.any { userText.contains(it) }) return null
        if (YESTERDAY_EN_CUE.containsMatchIn(userText)) return null
        if (FUTURE_ONLY_RELATIVE_EN_CUE.containsMatchIn(userText)) return today.plusDays(1)
        if (NEXT_WEEK_CUE.containsMatchIn(userText) || NEXT_WEEK_HINDI.any { userText.contains(it) }) {
            return today.plusWeeks(1)
        }
        if (END_OF_NEXT_MONTH_CUE.containsMatchIn(userText) || END_OF_NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return YearMonth.from(today).plusMonths(1).atEndOfMonth()
        }
        if (NEXT_MONTH_CUE.containsMatchIn(userText) || NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return today.plusMonths(1)
        }
        return resolveTextDate(userText, today, priorText)?.takeIf { it.isAfter(today) }
    }

    fun resolveExplicitPastOrTodayDateFromText(userText: String, today: LocalDate, priorText: String): LocalDate? {
        if (userText.isBlank()) return null
        if (TODAY_CUE.containsMatchIn(userText) || TODAY_HINDI.any { userText.contains(it) }) return today
        if (YESTERDAY_CUE.containsMatchIn(userText) || YESTERDAY_HINDI.any { userText.contains(it) }) return today.minusDays(1)
        return resolveTextDate(userText, today, priorText)
    }

    fun extractExactDateFromPrompt(text: String): LocalDate? =
        MONTH_YEAR_IN_TEXT.find(text)?.let { m ->
            val day = parseDayToken(m.groupValues[1]) ?: return@let null
            val month = parseMonthName(m.groupValues[2]) ?: return@let null
            val year = m.groupValues[3].toIntOrNull() ?: return@let null
            runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }

    /** Extracts the target projection date embedded when asking when a hypothetical repayment occurs. */
    fun extractProjectionDateFromPrompt(text: String): LocalDate? {
        if (text.isBlank()) return null
        PROJECTION_PROMPT_EN_DATE.find(text)?.groupValues?.getOrNull(1)?.let { seg ->
            findAllTextDateHits(seg, LocalDate.of(2026, 1, 1)).firstOrNull()?.let { return it.date }
        }
        PROJECTION_PROMPT_HI_DATE.find(text)?.groupValues?.getOrNull(1)?.let { seg ->
            findAllTextDateHits(seg, LocalDate.of(2026, 1, 1)).firstOrNull()?.let { return it.date }
        }
        return null
    }

    fun hasExplicitDateOrDurationCue(rawText: String): Boolean {
        val text = normalizeDateText(rawText)
        if (text.isBlank()) return false
        val durationText = text.replace(EVERY_DURATION_RATE_CUE, " ")
        if (ISO_DATE_IN_TEXT.containsMatchIn(text) ||
            DMY_NUMERIC_IN_TEXT.containsMatchIn(text) ||
            YEAR_IN_TEXT.containsMatchIn(text) ||
            TODAY_CUE.containsMatchIn(text) ||
            TODAY_HINDI.any { text.contains(it) } ||
            YESTERDAY_CUE.containsMatchIn(text) ||
            YESTERDAY_HINDI.any { text.contains(it) } ||
            TOMORROW_CUE.containsMatchIn(text) ||
            TOMORROW_HINDI.any { text.contains(it) } ||
            DAY_AFTER_TOMORROW_CUE.containsMatchIn(text) ||
            DAY_AFTER_TOMORROW_HINDI.any { text.contains(it) } ||
            NEXT_MONTH_CUE.containsMatchIn(text) ||
            NEXT_MONTH_HINDI.any { text.contains(it) } ||
            NEXT_YEAR_CUE.containsMatchIn(text) ||
            END_OF_NEXT_MONTH_CUE.containsMatchIn(text) ||
            END_OF_NEXT_MONTH_HINDI.any { text.contains(it) } ||
            END_OF_THIS_MONTH_CUE.containsMatchIn(text) ||
            END_OF_THIS_MONTH_HINDI.any { text.contains(it) } ||
            VAGUE_MONTH_NO_DAY_CUE.containsMatchIn(text) ||
            VAGUE_MONTH_NO_DAY_HINDI.any { text.contains(it) } ||
            RELATIVE_DURATION_IN_TEXT.containsMatchIn(durationText) ||
            DURATION_LATER_IN_TEXT.containsMatchIn(durationText) ||
            HINDI_RELATIVE_DURATION_IN_TEXT.containsMatchIn(durationText) ||
            STANDALONE_DURATION.containsMatchIn(durationText)
        ) return true
        return MONTH_WITHOUT_YEAR_IN_TEXT.findAll(text).any { m ->
            !isModalMay(m.groupValues[1].ifBlank { m.groupValues[2] }, text, m.range.last + 1)
        }
    }

    fun hasVagueMonthWithoutDay(rawText: String): Boolean {
        val text = normalizeDateText(rawText)
        if (text.isBlank()) return false
        if (ISO_DATE_IN_TEXT.containsMatchIn(text) ||
            TODAY_CUE.containsMatchIn(text) ||
            TODAY_HINDI.any { text.contains(it) } ||
            YESTERDAY_CUE.containsMatchIn(text) ||
            YESTERDAY_HINDI.any { text.contains(it) } ||
            REL_DAY_THEN_MONTH_IN_TEXT.containsMatchIn(text) ||
            REL_MONTH_THEN_DAY_IN_TEXT.containsMatchIn(text) ||
            DAY_MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text) ||
            HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text) ||
            HINDI_MONTH_DAY_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text) ||
            MONTH_YEAR_IN_TEXT.find(text)?.groupValues?.getOrNull(1)?.isNotEmpty() == true ||
            HINDI_MONTH_YEAR_IN_TEXT.find(text)?.groupValues?.getOrNull(1)?.isNotEmpty() == true
        ) {
            return false
        }
        return VAGUE_MONTH_NO_DAY_CUE.containsMatchIn(text) || VAGUE_MONTH_NO_DAY_HINDI.any { text.contains(it) }
    }

    fun userTextContainsDateHint(text: String): Boolean =
        text.isNotBlank() && (
            DATE_HINT_CUE.containsMatchIn(text) ||
                DATE_HINT_HINDI.any { text.contains(it) } ||
                TODAY_CUE.containsMatchIn(text) ||
                TOMORROW_CUE.containsMatchIn(text) ||
                ISO_DATE_IN_TEXT.containsMatchIn(text)
            )

    private fun toPaise(rawNumber: String): Long? {
        val bd = rawNumber.replace(",", "").toBigDecimalOrNull() ?: return null
        val paise = runCatching { bd.multiply(BigDecimal(100)).toLong() }.getOrNull() ?: return null
        return paise.takeIf { it > 0 }
    }

    private fun parseMonthName(token: String): Int? = when (token.lowercase().take(3)) {
        "jan" -> 1
        "feb" -> 2
        "mar" -> 3
        "apr" -> 4
        "may" -> 5
        "jun" -> 6
        "jul" -> 7
        "aug", "agu" -> 8
        "sep", "set" -> 9
        "oct", "oco" -> 10
        "nov" -> 11
        "dec" -> 12
        else -> null
    }

    private fun parseHindiMonthName(token: String): Int? = HINDI_MONTH_MAP[token]

    private fun parseDayToken(raw: String, prefix: String = ""): Int? {
        val cleaned = raw.trim().lowercase()
        if (cleaned.isEmpty()) return null
        if (cleaned == "do" && prefix.isNotBlank() && VERB_BEFORE_DO.containsMatchIn(prefix)) return null
        return cleaned.toIntOrNull()?.takeIf { it in 1..31 }
            ?: DAY_WORD_MAP[cleaned]
            ?: HINDI_DAY_WORD_MAP[raw.trim()]
    }

    private fun parseDurationCount(raw: String): Long? {
        val norm = normalizeDigits(raw).trim()
        return norm.toLongOrNull() ?: DURATION_COUNT_WORD_MAP[norm.lowercase()] ?: DURATION_COUNT_WORD_MAP[norm]
    }

    private fun addDuration(base: LocalDate, amount: Long?, unitRaw: String): LocalDate? {
        val n = amount?.takeIf { it > 0 } ?: return null
        val u = unitRaw.lowercase()
        return when {
            u.startsWith("day") || u == "din" || u == "दिन" -> base.plusDays(n)
            u.startsWith("week") || u.startsWith("haft") || u == "सप्ताह" || u == "हफ्ते" || u == "हफ्ता" -> base.plusWeeks(n)
            u.startsWith("month") || u.startsWith("mahin") || u == "महीने" || u == "महीना" || u == "माह" -> base.plusMonths(n)
            u.startsWith("year") || u == "saal" || u == "साल" -> base.plusYears(n)
            else -> null
        }
    }

    private fun isModalMay(rawMonth: String, fullText: String, matchEnd: Int): Boolean {
        if (rawMonth != "may") return false // Only lowercase "may" can be an English modal verb.
        val after = fullText.substring(matchEnd)
        return MODAL_MAY_FOLLOWING.containsMatchIn(after)
    }

    private fun resolveRelativeMonthDate(baseToday: LocalDate, relMonthToken: String, rawDay: String): LocalDate? {
        val offset = if (REL_NEXT_MONTH_TEST.containsMatchIn(relMonthToken)) 1L else 0L
        val ym = YearMonth.from(baseToday).plusMonths(offset)
        val trimmed = rawDay.trim()
        val clean = trimmed.lowercase()
        if (clean in REL_BOUNDARY_END || trimmed in REL_BOUNDARY_END) return ym.atEndOfMonth()
        val day = if (clean == "first") 1 else parseDayToken(trimmed) ?: return null
        return runCatching { ym.atDay(day) }.getOrNull()
    }

    // ---- Surface name / speaker patterns

    private val SPEAKER_WORDS = setOf("maine", "mene", "main", "mai", "humne", "hamne", "hum", "i", "मैंने", "मैने", "मैं", "हमने")

    private val MULTI_LOAN_SPLIT_REGEX = Regex("""\s*(?:;|\n+|,\s*(?:and|aur|और)\s+|,\s*(?!\d{4}\b)|\s+(?:and|aur|और)\s+)\s*""", RegexOption.IGNORE_CASE)
    private val LEADING_ELLIPTICAL_BORROWER = Regex(
        """^([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:ko|को|ne|ने|at|for|₹|\d|rs\.?)""",
        RegexOption.IGNORE_CASE,
    )

    private val BORROWER_FROM_LOAN_TEXT = Regex(
        """\b(?:lent|lend|gave|give|giving|grant|granted|issue|issued|extend|extended|sanction|sanctioned|disburse|disbursed)\s+([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:\d[\d,.]*(?:rs|k)?\b|₹|\b(?:rs|rupee|rupp?e|rupaye|rupi|five|two|three|one|ten|twenty|fifty|on|at|for|(?:a\s+)?loan)\b)|\b(?:lent|lend|gave|give|giving|grant|granted|issue|issued|extend|extended|sanction|sanctioned|disburse|disbursed)\s+(?:[\d,.]+(?:\s*(?:₹|rs\.?|rupees?|rupp?es?|rupaye))?|money|₹\s*[\d,.]+|(?:a\s+)?loan(?:\s+of\s+[\d,.]+)?)\s+to\s+([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\b|\b(?:give|gave|lend|lent|loan)\s+to\s+([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:\d[\d,.]*(?:rs|k)?\b|₹|\b(?:rs|rupee|rupp?e|five|two|three|one|ten|loan)\b)|(?:^|[.!?]\s+|,\s*|\band\s+)(?:(?:today|yesterday|aaj|kal)\s+)?([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:took|take|taking|borrowed|borrow|borrowing)\s+(?:(?:a\s+)?loan\b|\d[\d,.]*(?:rs|k)?\b|₹|\b(?:rs|rupee|rupp?e|one|two|three|four|five|ten|twenty|fifty|some|money)\b)|(?<!\p{L})([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:ne|ने)\s+(?:mujh\s*se|mere\s*se|ham\s*se|hum\s*se|मुझ\s*से|मेरे\s*से|हम\s*से)|(?<![\p{L}\p{M}])(?!(?:maine|mene|main|mai|humne|hamne|usne|मैंने|मैने|मैं|हमने|उसने)(?![\p{L}\p{M}]))([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:ne|ने)\s+(?:(?:mujhe|mujh\s*se|mere\s*se|ham\s*se|hum\s*se|मुझे|मुझ\s*से|मेरे\s*से|हम\s*से)\s+)?(?:₹|[\d,.]+\s*(?:k|lakh|lac|rs|rupees?|रुपय|रुपए|रूपय|रूपए|लाख|हज़ार|हजार)?|udhaar|udhar|loan|उधार|लोन|कर्ज़|कर्ज|ऋण|[^\n;]*?(?:हज़ार|हजार|लाख|रुपये|रुपए|रूपये|रूपए))[^\n;]*?(?:\b(?:liye|liya)\b|(?<![\p{L}\p{M}])(?:लिए|लिया)(?![\p{L}\p{M}]))|\b(?:for|is|when\s+is)\s+([A-Za-z\u0900-\u097F]{2,30})'?s\b|(?:(?:aaj|kal|maine|mene|main|mai|humne|hamne|hum|आज|कल|मैंने|मैने|मैं|हमने)\s+)?(?<!\p{L})([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:ko|को)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBJECT_NAME_IN_STATEMENT = Regex(
        """(?<!\p{L})([A-Za-z\u0900-\u097F]{2,30})\s+(?:ne|ने|paid|returned|repaid|owes?|(?:give|gives|gave|giving|pay|pays|paying|return|returns|returning|send|sends|sent)\s+(?:me|us|back|[\d,]+|₹|rs\.?|rupees?|rupp?es?|rupaye)|take\s+(?:a\s+)?loan)(?!\p{L})|\b(?:from|for)\s+([A-Za-z\u0900-\u097F]{2,30})\b|\b([A-Za-z\u0900-\u097F]{2,30})'s\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NON_BORROWER_WORDS = setOf(
        "i", "he", "she", "we", "they", "who", "when", "what", "which", "did", "do", "does", "has", "have", "had", "if",
        "at", "on", "by", "from", "to", "for", "of", "in", "with", "and", "or", "will", "would", "can", "should", "want", "am", "is", "are",
        "me", "him", "her", "them", "you", "us", "someone", "anyone", "somebody", "anybody", "nobody",
        "give", "gave", "giving", "lend", "lent", "take", "took", "taking", "borrow", "borrowed", "return", "returned", "returning", "pay", "paid", "paying",
        "money", "mony", "loan", "fixed", "open", "this", "that", "the", "a", "an", "new", "some", "please", "pls", "bro", "sir",
        "today", "tomorrow", "yesterday", "tmrw", "aaj", "kal", "parso", "mahine", "mahina", "saal", "din", "hafte", "hafta", "tarikh", "tareekh",
        "date", "month", "year", "week", "day", "byaaj", "byaj", "interest", "intrest", "interst", "intrst", "intreset", "udhar", "udhaar",
        "paisa", "paise", "rupaye", "rupees", "rupee", "ruppes", "rupes", "rupi", "rupiya", "rupiye", "rs",
        "principal", "amount", "amout", "amnt", "balance", "balnce", "balanc", "pending", "total", "ko", "ne", "se", "ki", "ka", "ke", "me", "mein", "pe", "per", "par",
        "simple", "compound", "monthly", "yearly", "weekly", "daily", "percent", "parsent", "persent",
        "mujhse", "mujhe", "mere", "mujh", "hum", "humse", "usne", "woh", "vah", "मुझसे", "मेरे", "मुझ", "मुझे", "हम", "हमसे", "उसने", "उसको", "उसे", "वह",
        "और", "ही", "तो", "भी", "अगले", "अगला", "इस", "इसी", "पहली", "पहला", "पहले", "दूसरी",
        "जनवरी", "फ़रवरी", "फरवरी", "मार्च", "अप्रैल", "अप्रेल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "सितम्बर", "अक्टूबर", "अक्तूबर", "नवंबर", "नवम्बर", "दिसंबर", "दिसम्बर",
        "इंटरेस्ट", "इन्ट्रेस्ट", "ब्याज", "लोन", "उधार", "मूलधन", "राशि", "पैसा", "पैसे", "रुपये", "रुपए", "हिसाब", "किश्त", "भुगतान", "कर्ज़", "कर्ज",
        "jan", "january", "janury", "janurary", "feb", "february", "febuary", "februry", "mar", "march", "apr", "april", "aprl", "aprail",
        "may", "jun", "june", "jul", "july", "aug", "august", "augest", "agust", "sep", "sept", "september", "septmber", "setember",
        "oct", "october", "octuber", "nov", "november", "novmber", "dec", "december", "decmber",
    )

    // ---- Date patterns & lookup maps

    private val YEAR_IN_TEXT = Regex(
        """(?<!₹)(?<!₹ )\b(?:20[123]\d)\b(?!\s*(?:rupees?|rs\.?|inr|%|/-|रुपये|रुपए))""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
        """\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b|(?<![\p{L}\p{M}])(जनवरी|फ़रवरी|फरवरी|मार्च|अप्रैल|अप्रेल|मई|जून|जुलाई|अगस्त|सितंबर|सितम्बर|अक्टूबर|अक्तूबर|ऑक्टूबर|नवंबर|नवम्बर|दिसंबर|दिसम्बर)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )
    private val MODAL_MAY_FOLLOWING = Regex("""^\s+(?:be|have|not|also|need|pay|pays|return|returns|ask|give|take|get|make|come|go)\b""", RegexOption.IGNORE_CASE)
    private val ISO_DATE_IN_TEXT = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
    private val DMY_NUMERIC_IN_TEXT = Regex("""\b([0-3]?\d)[/-]([01]?\d)[/-]((?:20)?\d{2})\b""")

    private val DAY_WORD_MAP = mapOf(
        "first" to 1, "one" to 1,
        "second" to 2, "two" to 2,
        "third" to 3, "three" to 3,
        "fourth" to 4, "four" to 4,
        "fifth" to 5, "five" to 5,
        "sixth" to 6, "six" to 6,
        "seventh" to 7, "seven" to 7,
        "eighth" to 8, "eight" to 8,
        "ninth" to 9, "nine" to 9,
        "tenth" to 10, "ten" to 10,
        "eleventh" to 11, "eleven" to 11,
        "twelfth" to 12, "twelve" to 12,
        "thirteenth" to 13, "fourteenth" to 14,
        "fifteenth" to 15, "fifteen" to 15,
        "sixteenth" to 16, "seventeenth" to 17, "eighteenth" to 18, "nineteenth" to 19,
        "twentieth" to 20, "twenty" to 20,
        "thirtieth" to 30, "thirty" to 30,
        "ek" to 1, "aik" to 1, "pehli" to 1, "pahli" to 1, "pehla" to 1, "pahla" to 1, "pehle" to 1,
        "do" to 2, "dusri" to 2, "doosri" to 2, "dusra" to 2, "doosra" to 2,
        "teen" to 3, "teesri" to 3, "tisri" to 3, "teesra" to 3, "tisra" to 3,
        "char" to 4, "chaar" to 4, "chauthi" to 4, "chautha" to 4,
        "paanch" to 5, "panch" to 5, "paanchvi" to 5, "panchvi" to 5,
        "che" to 6, "chhe" to 6, "chhah" to 6,
        "saat" to 7, "sat" to 7,
        "aath" to 8, "ath" to 8,
        "nau" to 9,
        "das" to 10, "dus" to 10,
        "gyarah" to 11, "gyara" to 11,
        "barah" to 12, "bara" to 12,
        "terah" to 13, "tera" to 13,
        "chaudah" to 14, "chauda" to 14,
        "pandrah" to 15, "pandra" to 15,
        "solah" to 16, "sola" to 16,
        "satrah" to 17, "satra" to 17,
        "atharah" to 18, "athara" to 18,
        "unnis" to 19, "unnees" to 19,
        "bees" to 20, "bis" to 20,
        "ikkees" to 21, "ikkis" to 21,
        "baees" to 22, "bais" to 22,
        "pachis" to 25, "pachees" to 25, "pachchis" to 25,
        "tees" to 30, "tis" to 30,
        "ikattis" to 31, "ikatis" to 31,
    )
    private val HINDI_DAY_WORD_MAP = mapOf(
        "एक" to 1, "पहली" to 1, "पहला" to 1, "पहले" to 1,
        "दो" to 2, "दूसरी" to 2, "दूसरा" to 2,
        "तीन" to 3, "तीसरी" to 3, "तीसरा" to 3,
        "चार" to 4, "चौथी" to 4, "चौथा" to 4,
        "पांच" to 5, "पाँच" to 5, "पांचवीं" to 5, "पाँचवीं" to 5,
        "छह" to 6, "छः" to 6, "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10,
        "ग्यारह" to 11, "बारह" to 12, "तेरह" to 13, "चौदह" to 14, "पंद्रह" to 15,
        "सोलह" to 16, "सत्रह" to 17, "अठारह" to 18, "उन्नीस" to 19, "बीस" to 20,
        "पच्चीस" to 25, "तीस" to 30, "इकतीस" to 31,
    )
    private val DAY_WORD_ALT = DAY_WORD_MAP.keys.sortedByDescending { it.length }.joinToString("|")
    private val HINDI_DAY_WORD_ALT = HINDI_DAY_WORD_MAP.keys.sortedByDescending { it.length }.joinToString("|")
    private val VERB_BEFORE_DO = Regex("""\b(?:kar|de|bata|likh|bhej|dikha|jod|badal)\s+$""", RegexOption.IGNORE_CASE)
    private const val MONTH_NAME_ALT = "jan(?:u(?:a?r)?y)?|feb(?:r?u(?:a?r)?y)?|mar(?:ch)?|apr(?:il|ail)?|may|jun(?:e)?|jul(?:y)?|a(?:ug|gus)(?:ust|est)?|sep(?:t(?:e?mbe?r)?)?|set(?:e?mbe?r)?|oct(?:o?m?be?r|uber)?|nov(?:e?mbe?r)?|dec(?:e?mbe?r)?"
    private const val HINDI_MONTH_NAME_ALT = "जनवरी|फ़रवरी|फरवरी|मार्च|अप्रैल|अप्रेल|मई|जून|जुलाई|अगस्त|सितंबर|सितम्बर|अक्टूबर|अक्तूबर|ऑक्टूबर|नवंबर|नवम्बर|दिसंबर|दिसम्बर"

    private val MONTH_YEAR_IN_TEXT = Regex(
        """\b(?:($DAY_WORD_ALT|[0-3]?\d)(?:st|nd|rd|th)?\s+(?:(?:of|tarikh|tareekh(?:\s+of)?)\s+)?)?($MONTH_NAME_ALT)\s*,?\s*(20\d{2})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_DAY_YEAR_IN_TEXT = Regex(
        """($MONTH_NAME_ALT|$HINDI_MONTH_NAME_ALT)\s+(?:(?:of|tarikh|tareekh|की|तारीख|ता\.?)\s+)?($DAY_WORD_ALT|$HINDI_DAY_WORD_ALT|[0-3]?\d)(?:st|nd|rd|th)?\s*(?:तारीख|ता\.?)?\s*,?\s*(20\d{2})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DAY_MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
        """\b($DAY_WORD_ALT|[0-3]?\d)(?:st|nd|rd|th)?\s+(?:(?:of|tarikh|tareekh(?:\s+of)?)\s+)?($MONTH_NAME_ALT)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MONTH_DAY_WITHOUT_YEAR_IN_TEXT = Regex(
        """\b($MONTH_NAME_ALT)\s+($DAY_WORD_ALT|[0-3]?\d)(?:st|nd|rd|th)?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
        """([0-3]?\d|$HINDI_DAY_WORD_ALT)\s+(?:(?:तारीख|ता\.?)\s+)?($HINDI_MONTH_NAME_ALT)""",
    )
    private fun normalizeHindiSurfaceChars(raw: String): String {
        var out = raw
        if ('\u095E' in out || "फ़" in out) {
            out = out.replace("\u095E", "फ").replace("फ़", "फ")
        }
        if ('\u095C' in out) {
            out = out.replace("\u095C", "ड़")
        }
        if ('\u095D' in out) {
            out = out.replace("\u095D", "ढ़")
        }
        if ("रूप" in out) {
            out = out.replace("रूपये", "रुपये").replace("रूपए", "रुपए").replace("रूपया", "रुपया")
        }
        return out
    }

    private fun normalizeDateText(rawText: String): String =
        normalizeHindiMayHomophone(normalizeDigits(normalizeHindiSurfaceChars(rawText)))

    /**
     * Android Hindi speech recognition frequently transcribes "मई" (May) as the homophone "मैं".
     * Rewrite "मैं" -> "मई" only where the surrounding grammar rules out the pronoun "I".
     */
    internal fun normalizeHindiMayHomophone(text: String): String {
        if (!text.contains("मैं")) return text
        var out = HINDI_DOUBLE_PRONOUN_MAY.replace(text) { "${it.groupValues[1]} मई " }
        out = HINDI_DAY_THEN_MAY.replace(out) { "${it.groupValues[1]} मई${it.groupValues[2]}" }
        out = HINDI_MAY_BEFORE_YEAR.replace(out) { "मई ${it.groupValues[1]}" }
        out = HINDI_MAY_KE_MAHINE.replace(out, "मई के महीने")
        out = HINDI_MAY_KI_OR_MONTH.replace(out, "मई")
        if (HINDI_PASSIVE_QUERY_CUE.containsMatchIn(out) && !HINDI_FIRST_PERSON_ACTION_VERB.containsMatchIn(out)) {
            out = HINDI_QUERY_MAY_DAY_TAK.replace(out) { "मई ${it.groupValues[1]}" }
        }
        return out
    }

    private val HINDI_MONTH_DAY_WITHOUT_YEAR_IN_TEXT = Regex(
        """($HINDI_MONTH_NAME_ALT)\s+(?:(?:की|तारीख|ता\.?)\s+)?([0-3]?\d|$HINDI_DAY_WORD_ALT)(?![\d\p{L}\p{M}])""",
    )
    private val HINDI_DOUBLE_PRONOUN_MAY = Regex(
        """(?<![\p{L}\p{M}])(मुझे|मेरा|मेरे|मेरी)\s+मैं\s+(?=(?:की\s+|तारीख\s+|ता\.?\s*)?(?:[0-3]?\d|$HINDI_DAY_WORD_ALT|20\d{2}|के\s+महीने)(?![\d\p{L}\p{M}]))""",
    )
    private val HINDI_DAY_THEN_MAY = Regex(
        """(?<![\d\p{L}\p{M}])([0-3]?\d|$HINDI_DAY_WORD_ALT)\s+(?:तारीख\s+)?मैं(\s+(?:को|तक|से|तारीख|ता\.?|20\d{2})|\s*$)""",
    )
    private val HINDI_MAY_BEFORE_YEAR = Regex(
        """(?<![\p{L}\p{M}])मैं\s+(20\d{2})(?!\d)""",
    )
    private val HINDI_MAY_KE_MAHINE = Regex(
        """(?<![\p{L}\p{M}])मैं\s+के\s+महीने(?![\p{L}\p{M}])""",
    )
    private val HINDI_MAY_KI_OR_MONTH = Regex(
        """(?<![\p{L}\p{M}])मैं(?=\s+(?:की\s+(?:[0-3]?\d|$HINDI_DAY_WORD_ALT|तारीख)|महीने|माह)(?![\d\p{L}\p{M}]))""",
    )
    private val HINDI_QUERY_MAY_DAY_TAK = Regex(
        """(?<![\p{L}\p{M}])मैं\s+((?:[0-3]?\d|$HINDI_DAY_WORD_ALT)(?![\d\p{L}\p{M}])\s*(?:तारीख\s+)?तक(?![\p{L}\p{M}]))""",
    )
    private val HINDI_PASSIVE_QUERY_CUE = Regex(
        """कितना\s+(?:ब्याज|बकाया|पैसा|हिसाब)|ब्याज\s+(?:मिलेगा|बनेगा|हुआ|होगा)|बकाया\s+है""",
    )
    private val HINDI_FIRST_PERSON_ACTION_VERB = Regex(
        """(?<![\p{L}\p{M}])(?:दूं|दूँ|दूंगा|दूँगा|दूंगी|दूँगी|लूं|लूँ|लूंगा|लूँगा|लौटा|दिया|दिए|लिया|लिए|करूं|करूँ|करूंगा|करूँगा)(?![\p{L}\p{M}])""",
    )
    private val HINDI_MONTH_YEAR_IN_TEXT = Regex(
        """(?:([0-3]?\d|$HINDI_DAY_WORD_ALT)\s+(?:(?:तारीख|ता\.?)\s+)?)?($HINDI_MONTH_NAME_ALT)\s*,?\s*(20\d{2})""",
    )
    private val HINDI_MONTH_MAP = mapOf(
        "जनवरी" to 1,
        "फ़रवरी" to 2, "फरवरी" to 2,
        "मार्च" to 3,
        "अप्रैल" to 4, "अप्रेल" to 4,
        "मई" to 5,
        "जून" to 6,
        "जुलाई" to 7,
        "अगस्त" to 8,
        "सितंबर" to 9, "सितम्बर" to 9,
        "अक्टूबर" to 10, "अक्तूबर" to 10, "ऑक्टूबर" to 10,
        "नवंबर" to 11, "नवम्बर" to 11,
        "दिसंबर" to 12, "दिसम्बर" to 12,
    )

    private val DURATION_COUNT_WORD_MAP = mapOf(
        "one" to 1L, "ek" to 1L, "aik" to 1L, "एक" to 1L,
        "two" to 2L, "do" to 2L, "दो" to 2L,
        "three" to 3L, "teen" to 3L, "तीन" to 3L,
        "four" to 4L, "char" to 4L, "chaar" to 4L, "चार" to 4L,
        "five" to 5L, "paanch" to 5L, "panch" to 5L, "पांच" to 5L, "पाँच" to 5L,
        "six" to 6L, "chhe" to 6L, "che" to 6L, "छह" to 6L,
        "seven" to 7L, "saat" to 7L, "सात" to 7L,
        "eight" to 8L, "aath" to 8L, "आठ" to 8L,
        "nine" to 9L, "nau" to 9L, "नौ" to 9L,
        "ten" to 10L, "das" to 10L, "दस" to 10L,
        "twelve" to 12L, "barah" to 12L, "बारह" to 12L,
        "fifteen" to 15L, "pandrah" to 15L, "पंद्रह" to 15L,
        "twenty" to 20L, "bees" to 20L, "बीस" to 20L,
        "thirty" to 30L, "tees" to 30L, "तीस" to 30L,
    )
    private val DURATION_COUNT_ALT = DURATION_COUNT_WORD_MAP.keys.sortedByDescending { it.length }.joinToString("|")
    private val RELATIVE_DURATION_IN_TEXT = Regex(
        """\b(?:after|in|within|by)\s+(\d{1,2}|$DURATION_COUNT_ALT)\s+(days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DURATION_LATER_IN_TEXT = Regex(
        """\b(\d{1,2}|$DURATION_COUNT_ALT)\s+(days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal)\s+(?:later|after|from now|baad|ke baad|me|mein)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HINDI_RELATIVE_DURATION_IN_TEXT = Regex(
        """(\d{1,2}|$DURATION_COUNT_ALT)\s+(दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल)\s*(?:के\s+)?(?:बाद|में)""",
    )
    private val ANY_DURATION_TOKEN = Regex(
        """\b(?:\d{1,2}|$DURATION_COUNT_ALT)\s*(?:(?:days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal)\b|(?:दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल)(?![\p{L}\p{M}]))""",
        RegexOption.IGNORE_CASE,
    )
    private val STANDALONE_DURATION = Regex(
        """(?<![\p{L}\p{M}\d])(\d{1,2}|$DURATION_COUNT_ALT)\s*(days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal|दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल)(?![\p{L}\p{M}\d])""",
        RegexOption.IGNORE_CASE,
    )

    private const val REL_NEXT_MONTH_CORE = """(?:next\s+month|following\s+month|coming\s+month|ag[ae]?le\s+mahin[ae]|aane\s+wale\s+mahin[ae]|अगले\s+(?:महीने|माह)|आने\s+वाले\s+(?:महीने|माह))"""
    private const val REL_THIS_MONTH_CORE = """(?:(?:this|current)\s+month|isi?\s+mahin[ae]|(?:इस|इसी)\s+(?:महीने|माह))"""
    private const val REL_MONTH_CORE = """(?:the\s+)?(?:$REL_NEXT_MONTH_CORE|$REL_THIS_MONTH_CORE)"""
    private const val REL_ORDINAL_AND_BOUNDARY_ALT = "last|end|ending|aakhiri|akhiri|ant|अंत|आखिरी|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|thirteenth|fourteenth|fifteenth|sixteenth|seventeenth|eighteenth|nineteenth|twentieth|thirtieth"
    private val REL_NEXT_MONTH_TEST = Regex("""next|following|coming|agl|agale|aane|अगले|आने""", RegexOption.IGNORE_CASE)
    private val REL_BOUNDARY_END = setOf("last", "end", "ending", "aakhiri", "akhiri", "ant", "अंत", "आखिरी")
    private val REL_DAY_THEN_MONTH_IN_TEXT = Regex(
        """(?<![\p{L}\d])(?:($REL_ORDINAL_AND_BOUNDARY_ALT)\s+(?:days?\s+(?:of\s+(?:the\s+)?)?|of\s+(?:the\s+)?|tarikh\s+(?:of\s+|ki\s+)?|tareekh\s+(?:of\s+|ki\s+)?|की\s+|को\s+|तारीख\s+)?|([0-3]?\d)(?:st|nd|rd|th)\s+(?:days?\s+(?:of\s+(?:the\s+)?)?|of\s+(?:the\s+)?)?|($DAY_WORD_ALT|$HINDI_DAY_WORD_ALT|[0-3]?\d)\s+(?:days?\s+of(?:\s+the)?|of(?:\s+the)?|tarikh\s+(?:of\s+|ki\s+)?|tareekh\s+(?:of\s+|ki\s+)?|की\s+तारीख|की|तारीख)\s+)($REL_MONTH_CORE)(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private val REL_MONTH_THEN_DAY_IN_TEXT = Regex(
        """(?<![\p{L}\d])($REL_MONTH_CORE)(?:'s)?\s+(?:(?:on|in|ki|ka|ke|को|की|के|में)\s+)*(?:(?:day|tarikh|tareekh|तारीख)\s+)?($REL_ORDINAL_AND_BOUNDARY_ALT|$DAY_WORD_ALT|$HINDI_DAY_WORD_ALT|[0-3]?\d)(?:st|nd|rd|th)?(?:\s*(?:day|tarikh|tareekh|दिन|तारीख))?(?![\p{L}\d]|(?:\s*%))""",
        RegexOption.IGNORE_CASE,
    )

    private val NEXT_YEAR_CUE = Regex("""\b(?:next\s+year|agle\s+saal)\b|अगले\s+साल""", RegexOption.IGNORE_CASE)
    private val TODAY_CUE = Regex("""\b(today|aaj)\b""", RegexOption.IGNORE_CASE)
    private val TODAY_HINDI = listOf("आज")
    private val TOMORROW_CUE = Regex("""\b(tomorrow|tmrw|tommorow|tomorow|kal)\b""", RegexOption.IGNORE_CASE)
    private val FUTURE_ONLY_RELATIVE_EN_CUE = Regex("""\b(tomorrow|tmrw|tommorow|tomorow)\b""", RegexOption.IGNORE_CASE)
    private val YESTERDAY_EN_CUE = Regex("""\b(yesterday|yestarday|ystrday)\b""", RegexOption.IGNORE_CASE)
    private val INR_MARKER = Regex("""₹|\b(?:inr|rs\.?|rupp?ees?|rupaye|rupiya|rupiye|rupi)\b|रुपय|रुपए|रुपया""", RegexOption.IGNORE_CASE)
    private val FOREIGN_CURRENCY_SYMBOL = Regex("""(?:[\u0024€£¥]\s*[\d,]|[\d,]\s*[\u0024€£¥])""")
    private val FOREIGN_CURRENCY_WORD = Regex("""\b(usd|eur|gbp|aed|sar|cad|aud|sgd|jpy|chf|rub|cny|rmb|btc|krw|bdt|pkr|npr|lkr|thb|myr|dollars?|euros?|pounds?|dirhams?|riyals?|yen)\b""", RegexOption.IGNORE_CASE)
    private val TOMORROW_HINDI = listOf("कल")
    private val DAY_AFTER_TOMORROW_CUE = Regex("""\b(day after tomorrow|parso)\b""", RegexOption.IGNORE_CASE)
    private val DAY_AFTER_TOMORROW_HINDI = listOf("परसों")
    private val NEXT_WEEK_CUE = Regex("""\b(next week|agle hafte|agale hafte)\b""", RegexOption.IGNORE_CASE)
    private val NEXT_WEEK_HINDI = listOf("अगले हफ्ते", "अगले सप्ताह")
    private val NEXT_MONTH_CUE = Regex("""\b(next month|agle mahine)\b""", RegexOption.IGNORE_CASE)
    private val NEXT_MONTH_HINDI = listOf("अगले महीने", "अगले माह")
    private val END_OF_NEXT_MONTH_CUE = Regex("""\bend of next month\b""", RegexOption.IGNORE_CASE)
    private val END_OF_NEXT_MONTH_HINDI = listOf("अगले महीने के अंत")
    private val END_OF_THIS_MONTH_CUE = Regex("""\bend of (?:this )?month\b""", RegexOption.IGNORE_CASE)
    private val END_OF_THIS_MONTH_HINDI = listOf("इस महीने के अंत")
    private val PAYMENT_NOW_EN = Regex("""\b(?:right\s+now|now|today|aaj)\b|\babhi\b(?!\s+tak\b)""", RegexOption.IGNORE_CASE)
    private val PAYMENT_NOW_HI = Regex("""(?<![\p{L}\p{M}])(?:आज|अभी|अभि)(?![\p{L}\p{M}])(?!\s*तक(?![\p{L}\p{M}]))""")
    private val PAST_DURATION_EXCLUSION = Regex("""\b(?:last|past|ago|pehle|pichle|pichhle|before)\b|पिछले|पहले""", RegexOption.IGNORE_CASE)
    private val FUTURE_QUERY_DURATION_PREFIX = Regex(
        """(?<![\p{L}\p{M}])(?:agle|agale|next|after|in|within|अगले|आने\s+वाले)\s+(\d{1,2}|$DURATION_COUNT_ALT)\s+(days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal|दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल|वर्ष)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )
    private val FUTURE_QUERY_DURATION_SUFFIX = Regex(
        """(?<![\p{L}\p{M}\d])(\d{1,2}|$DURATION_COUNT_ALT)\s+(days?|weeks?|months?|years?|din|hafte|hafta|mahine|mahina|saal|दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल|वर्ष)\s+(?:baad|ke\s+baad|tak|from\s+now|later|बाद|तक)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )
    private val FULL_PAYOFF_CUE = Regex(
        """\b(?:poora|pura|full|entire|complete|whole|sab|sara|saara)\s+(?:paisa|paise|money|loan|karz|karj|udhaar|udhar|amount|balance|payment|repayment|dues?)\b|\ball\s+(?:the\s+)?(?:money|amount|balance|dues?)\b|\beverything\b|\b(?:loan|karz|karj)\s+(?:close|settle|band|khatam)\b|\b(?:close|settle)\s+(?:the\s+|this\s+)?loan\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FULL_PAYOFF_HINDI_CUE = listOf(
        "पूरा पैसा", "पूरा पैसे", "पूरे पैसे", "पूरी राशि", "सारा पैसा", "सारे पैसे", "सारी राशि",
        "सब पैसे", "पूरा लोन", "पूरा कर्ज़", "पूरा कर्ज", "पूरा बकाया", "कुल बकाया", "पूरा अमाउंट",
        "कर्ज़ बंद", "कर्ज बंद", "लोन बंद", "चुकता",
    )
    private val PRINCIPAL_BASIS_CONTEXT_CUE = Regex(
        """\b(?:original|principal|interest|basis|ongoing|instead|calculate|applied)\b|मूल|ब्याज|आधार""",
        RegexOption.IGNORE_CASE,
    )
    private val REPEAT_TWO_CUE = Regex("""\b(?:do\s+baar|2\s+baar|twice|two\s+times|2\s+times)\b|दो\s+बार""", RegexOption.IGNORE_CASE)
    private val REPEAT_THREE_CUE = Regex("""\b(?:teen\s+baar|3\s+baar|thrice|three\s+times|3\s+times)\b|तीन\s+बार""", RegexOption.IGNORE_CASE)
    private val DATE_HINT_CUE = Regex("""\b(\d{4}|jan|feb|mar|apr|may|jun|jul|aug|agust|sep|set|oct|nov|dec|today|tomorrow|tmrw|yesterday|next|month|week|day|year)\b""", RegexOption.IGNORE_CASE)
    private val DATE_HINT_HINDI = listOf("आज", "कल", "परसों", "महीने", "माह", "दिन", "सप्ताह", "साल", "जनवरी", "फ़रवरी", "फरवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर")
    private val YESTERDAY_CUE = Regex("""\b(yesterday|yestarday|ystrday|kal)\b""", RegexOption.IGNORE_CASE)
    private val YESTERDAY_HINDI = listOf("कल")
    private val VAGUE_MONTH_NO_DAY_CUE = Regex(
        """\b(?:this|last|current|previous|isi|is|pichle)\s+mahine\b|\b(?:this|last)\s+month\b""",
        RegexOption.IGNORE_CASE,
    )
    private val VAGUE_MONTH_NO_DAY_HINDI = listOf("इस महीने", "इसी महीने", "पिछले महीने", "इस माह", "पिछले माह")
    private val DUE_CLAUSE_CUE = Regex(
        """(?:\b(?:till|until|due(?:\s+on|\s+at)?|before|for|repay(?:ment)?(?:\s+in|\s+on|\s+at|\s+by)?|return(?:\s+it(?:\s+to\s+me)?)?(?:\s+(?:on|at|by|in|after|before))?|pay(?:able)?(?:\s+it)?(?:\s+(?:on|at|by|in|before))?|lauta(?:ye(?:gi|ga)?|na|ne|de(?:gi|ga)?)?|wapas\s+(?:kare(?:gi|ga)?|kar\s+de(?:gi|ga)?|de(?:gi|ga)?)?|vapas\s+(?:kare(?:gi|ga)?|de(?:gi|ga)?)?|chuka(?:ye(?:gi|ga)?|de(?:gi|ga)?)?)\b|लौटा(?:\s*(?:देगा|देगी|देंगे|एगा|एगी|ए|ना|ने))?|वापस\s*(?:करेगा|करेगी|देगा|देगी|कर\s*(?:देगा|देगी))?|चुका\s*(?:देगा|देगी|एगा|एगी)?)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val PROJECTION_HORIZON_BEFORE_DATE_CUE = Regex(
        """\b(?:how\s+much\s+(?:interest|intrest|total|balance|more)|interest\s+(?:i(?:'ll|\s+will|\s+would)|will\s+i|would\s+i|earned|gain|accumulated)|what(?:'ll|\s+will|\s+would)\s+be\s+the\s+(?:interest|intrest|total|balance|owed)|total\s+(?:interest|owed|balance)|kitna\s+(?:byaaj|byaj|total|baki|milega))[^\n]*?\b(?:till|until|by|through|upto|up\s+to|on|at)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val PROJECTION_HORIZON_AFTER_DATE_HI_CUE = Regex(
        """^\s*तक\s+(?:कितना|कुल|बकाया|ब्याज)""",
    )
    private val PROJECTION_PROMPT_EN_DATE = Regex(
        """project\s+interest\s+up\s+to\s+([0-9]{1,2}\s+[A-Za-z.]+\s+[0-9]{4})""",
        RegexOption.IGNORE_CASE,
    )
    private val PROJECTION_PROMPT_HI_DATE = Regex(
        """([0-9]{1,2}\s+[\p{L}\p{M}॰.]+\s+[0-9]{4})\s+तक\s+का\s+ब्याज""",
    )

    // ---- Amount & currency patterns

    private val CURRENCY_AMOUNT_PREFIX = Regex("""(?:₹|\b(?:rs\.?|inr|rupp?ees?|rupaye|rupiya|rupiye|rupi)\b)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val CURRENCY_AMOUNT_SUFFIX = Regex("""([\d,]+(?:\.\d{1,2})?)\s*(?:₹|(?:rs\.?|inr|rupp?ees?|rupaye|rupiya|rupiye|rupi)\b|(?:रुपये|रुपए|रुपया)(?![\p{L}\p{M}]))""", RegexOption.IGNORE_CASE)
    private val LAKH_UNIT_AMOUNT = Regex("""([\d,]+(?:\.\d{1,2})?)\s*(?:(?:lakh|lac)\b|लाख(?![\p{L}\p{M}]))""", RegexOption.IGNORE_CASE)
    private val THOUSAND_UNIT_AMOUNT = Regex("""([\d,]+(?:\.\d{1,2})?)\s*(?:(?:k|hazaar|hajar|thousand)\b|(?:हज़ार|हजार)(?![\p{L}\p{M}]))""", RegexOption.IGNORE_CASE)
    private val PERCENT_TOKEN = Regex("""[\d.]+\s*(?:%|(?:per\s+cent|percent(?:age)?|parsent|persent|प्रतिशत|परसेंटेज|परसेंट|पर्सेंट|परसेन्ट|पर्सेन्ट|फ़ीसदी|फीसदी)(?![\p{L}\p{M}]))""", RegexOption.IGNORE_CASE)
    private val NUMBER_TOKEN = Regex("""\b(\d[\d,]*(?:\.\d{1,2})?)\b""")
    private val BARE_RATE_PERIOD_ALT =
        """per\s+(?:month|year|annum|week|day)|monthly|yearly|annually|weekly|daily|quarterly|half[- ]?yearly|p\.?a\.?|mahin[ea](?:\s+ka)?|saal(?:\s+ka)?|salana|haft[ea](?:\s+ka)?|roz(?:\s+ka)?|din\s+ka|प्रति\s*(?:माह|वर्ष|सप्ताह|दिन)|मासिक|वार्षिक|सालाना|साप्ताहिक|दैनिक|तिमाही|छमाही"""
    private val BARE_RATE_REPLY_REGEX = Regex(
        """^(\d+(?:\.\d{1,2})?)(?:\s+($BARE_RATE_PERIOD_ALT))?[.!?,]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val BARE_RATE_WORD_REPLY_REGEX = Regex(
        """^(.+?)(?:\s+($BARE_RATE_PERIOD_ALT))?[.!?,]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val STANDALONE_NUMBER = Regex("""^\s*[\d,]+(?:\.\d{1,2})?\s*$""")
    private val WORD_AMOUNT_MAP = mapOf(
        "five hundred" to 500L, "पांच सौ" to 500L, "पाँच सौ" to 500L,
        "one thousand" to 1000L, "ek hazaar" to 1000L, "ek hajar" to 1000L, "एक हज़ार" to 1000L, "एक हजार" to 1000L,
        "dedh hazaar" to 1500L, "dedh hajar" to 1500L, "डेढ़ हज़ार" to 1500L,
        "two thousand" to 2000L, "do hazaar" to 2000L, "do hajar" to 2000L, "दो हज़ार" to 2000L, "दो हजार" to 2000L,
        "dhai hazaar" to 2500L, "dhai hajar" to 2500L, "ढाई हज़ार" to 2500L,
        "three thousand" to 3000L, "teen hazaar" to 3000L, "teen hajar" to 3000L, "तीन हज़ार" to 3000L, "तीन हजार" to 3000L,
        "four thousand" to 4000L, "char hazaar" to 4000L, "chaar hazaar" to 4000L, "चार हज़ार" to 4000L, "चार हजार" to 4000L,
        "five thousand" to 5000L, "paanch hazaar" to 5000L, "panch hazaar" to 5000L, "panch hajar" to 5000L, "पांच हज़ार" to 5000L, "पाँच हज़ार" to 5000L, "पांच हजार" to 5000L,
        "ten thousand" to 10000L, "das hazaar" to 10000L, "das hajar" to 10000L, "दस हज़ार" to 10000L, "दस हजार" to 10000L,
        "fifteen thousand" to 15000L, "pandrah hazaar" to 15000L, "पंद्रह हज़ार" to 15000L, "पंद्रह हजार" to 15000L,
        "twenty five thousand" to 25000L, "pachees hazaar" to 25000L, "pachis hazaar" to 25000L, "पच्चीस हज़ार" to 25000L, "पच्चीस हजार" to 25000L,
        "twenty thousand" to 20000L, "bees hazaar" to 20000L, "bis hazaar" to 20000L, "बीस हज़ार" to 20000L, "बीस हजार" to 20000L,
        "thirty thousand" to 30000L, "tees hazaar" to 30000L, "तीस हज़ार" to 30000L, "तीस हजार" to 30000L,
        "forty thousand" to 40000L, "chalis hazaar" to 40000L, "चालीस हज़ार" to 40000L, "चालीस हजार" to 40000L,
        "fifty thousand" to 50000L, "pachas hazaar" to 50000L, "पचास हज़ार" to 50000L, "पचास हजार" to 50000L,
        "one lakh" to 100000L, "ek lakh" to 100000L, "ek lac" to 100000L, "एक लाख" to 100000L,
        "dedh lakh" to 150000L, "डेढ़ लाख" to 150000L,
        "two lakh" to 200000L, "do lakh" to 200000L, "दो लाख" to 200000L,
        "dhai lakh" to 250000L, "ढाई लाख" to 250000L,
        "three lakh" to 300000L, "teen lakh" to 300000L, "तीन लाख" to 300000L,
        "five lakh" to 500000L, "paanch lakh" to 500000L, "panch lakh" to 500000L, "पांच लाख" to 500000L,
    )
    private val WORD_AMOUNT_ENTRIES = WORD_AMOUNT_MAP.entries.sortedByDescending { it.key.length }

    // ---- Rate, loan-type & basis patterns

    private val RATE_WORD_NUMBER_MAP = mapOf(
        "zero" to "0", "shunya" to "0", "शून्य" to "0", "जीरो" to "0", "ज़िरो" to "0",
        "aadha" to "0.5", "adha" to "0.5", "half" to "0.5", "आधा" to "0.5",
        "paun" to "0.75", "pauna" to "0.75", "पौन" to "0.75", "पौना" to "0.75",
        "ek" to "1", "aik" to "1", "one" to "1", "एक" to "1",
        "sava" to "1.25", "सवा" to "1.25",
        "dedh" to "1.5", "डेढ़" to "1.5", "डेढ़" to "1.5",
        "paune do" to "1.75", "पौने दो" to "1.75",
        "do" to "2", "two" to "2", "दो" to "2",
        "sava do" to "2.25", "सवा दो" to "2.25",
        "dhai" to "2.5", "ढाई" to "2.5", "sadhe do" to "2.5", "साढ़े दो" to "2.5", "साढ़े दो" to "2.5",
        "teen" to "3", "three" to "3", "तीन" to "3",
        "sava teen" to "3.25", "सवा तीन" to "3.25",
        "sadhe teen" to "3.5", "साढ़े तीन" to "3.5", "साढ़े तीन" to "3.5",
        "char" to "4", "chaar" to "4", "four" to "4", "चार" to "4",
        "sadhe char" to "4.5", "sadhe chaar" to "4.5", "साढ़े चार" to "4.5", "साढ़े चार" to "4.5",
        "paanch" to "5", "panch" to "5", "five" to "5", "पांच" to "5", "पाँच" to "5",
        "sadhe paanch" to "5.5", "sadhe panch" to "5.5", "साढ़े पांच" to "5.5", "साढ़े पाँच" to "5.5", "साढ़े पांच" to "5.5", "साढ़े पाँच" to "5.5",
        "che" to "6", "chhe" to "6", "chhah" to "6", "six" to "6", "छह" to "6", "छः" to "6", "छे" to "6", "छ" to "6",
        "saat" to "7", "sat" to "7", "seven" to "7", "सात" to "7",
        "aath" to "8", "ath" to "8", "eight" to "8", "आठ" to "8",
        "nau" to "9", "nine" to "9", "नौ" to "9",
        "das" to "10", "dus" to "10", "ten" to "10", "दस" to "10",
        "gyarah" to "11", "gyara" to "11", "eleven" to "11", "ग्यारह" to "11",
        "barah" to "12", "bara" to "12", "twelve" to "12", "बारह" to "12",
        "terah" to "13", "thirteen" to "13", "तेरह" to "13",
        "chaudah" to "14", "fourteen" to "14", "चौदह" to "14",
        "pandrah" to "15", "fifteen" to "15", "पंद्रह" to "15",
        "solah" to "16", "sixteen" to "16", "सोलह" to "16",
        "satrah" to "17", "seventeen" to "17", "सत्रह" to "17",
        "atharah" to "18", "eighteen" to "18", "अठारह" to "18",
        "unnis" to "19", "unnees" to "19", "nineteen" to "19", "उन्नीस" to "19",
        "bees" to "20", "bis" to "20", "twenty" to "20", "बीस" to "20",
        "pachis" to "25", "pachees" to "25", "twenty five" to "25", "पच्चीस" to "25",
        "tees" to "30", "thirty" to "30", "तीस" to "30",
        "chalis" to "40", "forty" to "40", "चालीस" to "40",
        "pachas" to "50", "fifty" to "50", "पचास" to "50",
    )
    private val RATE_WORD_ALT = RATE_WORD_NUMBER_MAP.keys.sortedByDescending { it.length }.joinToString("|")
    private val RATE_WORD_IN_TEXT = Regex("""(?<![\p{L}\p{M}])(?:$RATE_WORD_ALT)(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
    private const val PERCENT_WORD_ALT = """per\s+cent|percent(?:age)?|pratishat|pratisat|parsent|persent|fisdi|feesdi|(?:(?:rupaye|rupiye|rupiya|rupees?|rs\.?|रुपये|रुपए|रुपया|रूपये|रूपए|रूपया)\s+)?(?:saikda|taka|सैकड़ा|सैकड़ा|टके|टका)|प्रतिशत|परसेंटेज|परसेंट|पर्सेंट|परसेन्ट|पर्सेन्ट|फ़ीसदी|फीसदी"""
    private val QUART_3_MONTH_TOKEN = Regex("""3\s*(?:months?|mahin[ae]|महीने|महीना|माह)""")
    private val HALF_6_MONTH_TOKEN = Regex("""6\s*(?:months?|mahin[ae]|महीने|महीना|माह)""")
    private val EVERY_DURATION_RATE_CUE = Regex(
        """(?<![\p{L}\p{M}])(?:every|each|per|har|prati|हर|प्रति)\s+\d{1,3}\s+(?:days?|weeks?|months?|years?|din|hafte?|hafta|mahine?|mahina|saal|दिन|हफ्ते|हफ्ता|सप्ताह|महीने|महीना|माह|साल|वर्ष)(?![\p{L}\p{M}])""",
        RegexOption.IGNORE_CASE,
    )
    private val NO_INTEREST_EN_CUE = Regex(
        """\b(?:no\s+(?:interest|intrest|byaaj|byaj|vyaj)|without\s+(?:any\s+)?(?:interest|intrest|byaaj|byaj|vyaj)|interest[- ]?free|zero\s+(?:interest|intrest|byaaj|byaj|vyaj)|0\s+(?:interest|intrest|byaaj|byaj|vyaj)|koi\s+(?:bhi\s+)?(?:byaaj|byaj|vyaj)\s+nahi(?:n)?|bina\s+(?:kisi\s+)?(?:byaaj|byaj|vyaj)|bagair\s+(?:kisi\s+)?(?:byaaj|byaj|vyaj)|(?:byaaj|byaj|vyaj)\s+(?:nahi|nahin|free|mukt))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NO_INTEREST_HINDI_CUE = listOf(
        "कोई ब्याज नहीं", "कोई भी ब्याज नहीं", "ब्याज नहीं", "बिना ब्याज", "बिना किसी ब्याज",
        "बग़ैर ब्याज", "बगैर ब्याज", "ब्याज मुक्त", "ब्याज रहित", "शून्य ब्याज",
    )
    private val RATE_CHANGE_TARGET_REGEX = Regex(
        """(?:\d+(?:\.\d+)?|(?<![\p{L}\p{M}])(?:$RATE_WORD_ALT)(?![\p{L}\p{M}]))\s*(?:%|(?:$PERCENT_WORD_ALT)(?![\p{L}\p{M}]))\s*(?:se|to|ki\s+jagah|instead\s+of|के\s+बदले|की\s+जगह|से)\s*(\d+(?:\.\d+)?|(?<![\p{L}\p{M}])(?:$RATE_WORD_ALT)(?![\p{L}\p{M}]))\s*(?:%|(?:$PERCENT_WORD_ALT)(?![\p{L}\p{M}]))(?:\s*(?:per\s+)?(day|week|month|quarter|half[- ]?year|year|annum|daily|weekly|monthly|quarterly|half[- ]?yearly|yearly|mahine|saal|hafte|din|प्रति\s+माह|प्रति\s+वर्ष|मासिक|वार्षिक|साप्ताहिक|दैनिक))?""",
        RegexOption.IGNORE_CASE,
    )
    private val PERIOD_BEFORE_RATE_REGEX = Regex(
        """(?<![\p{L}\p{M}])(har\s+mahine|har\s+saal|har\s+hafte|har\s+din|every\s+month|every\s+year|every\s+week|every\s+day|monthly|yearly|weekly|daily|quarterly|half[- ]?yearly|हर\s+महीने|हर\s+माह|हर\s+साल|हर\s+हफ्ते|हर\s+सप्ताह|हर\s+दिन|प्रति\s+माह|प्रति\s+वर्ष|मासिक|वार्षिक|साप्ताहिक|दैनिक)\s*(?:ke\s+hisaab\s+se\s+)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val RATE_EXTRACT_REGEX = Regex(
        """(\d+(?:\.\d+)?|(?<![\p{L}\p{M}])(?:$RATE_WORD_ALT)(?![\p{L}\p{M}]))\s*(?:%|(?:$PERCENT_WORD_ALT)(?![\p{L}\p{M}]))\s*(?:(?:interest|intrest|interst|intrst|byaaj|byaj|vyaj|ब्याज)\s*(?:(?:par|pe|per|ke|ka|ki|पर|पे|के)\s*)?)?(?:(?:par|pe|पर|पे)\s+)?(?:(?:per|par|a|every|each|for(?:\s+(?:a|each|every))?|har|प्रति|हर)\s*(?:(?:aur|har)\s+)?(3\s*(?:months?|mahin[ae]|महीने|महीना|माह)|6\s*(?:months?|mahin[ae]|महीने|महीना|माह)|day|week|month|quarter|half[- ]?year|year|annum|mahine(?:\s+(?:ka|ki|par|per|ke\s+hisaab\s+se))?|mahina(?:\s+(?:ka|ki|par|per))?|saal(?:\s+(?:ka|ki|par|per))?|haft[ae](?:\s+(?:ka|ki|par|per))?|din(?:\s+(?:ka|ki|par|per))?|महीने(?:\s+(?:का|की|पर))?|माह(?:\s+(?:का|की|पर))?|साल(?:\s+(?:का|की|पर))?|वर्ष(?:\s+(?:का|की|पर))?|हफ्ते(?:\s+(?:का|की|पर))?|सप्ताह(?:\s+(?:का|की|पर))?|दिन(?:\s+(?:का|की|पर))?)|(day|week|month|quarter|half[- ]?year|year|annum|p\.?\s*a\.?|daily|weekly|monthly|quarterly|half[- ]?yearly|yearly|annual|mahine(?:\s+(?:ka|ki|par|per|ke\s+hisaab\s+se))?|mahina(?:\s+(?:ka|ki|par|per))?|saal(?:\s+(?:ka|ki|par|per))?|saalana|rozana|roz\s+(?:ka|ki)|din\s+(?:ka|ki)|hafte(?:\s+(?:ka|ki|par|per))?|प्रति माह|प्रति वर्ष|प्रति सप्ताह|प्रति दिन|मासिक|साप्ताहिक|दैनिक|रोज़ाना|रोजाना|वार्षिक|सालाना|तिमाही|छमाही|महीने\s+(?:का|की|पर)|माह\s+(?:का|की|पर)|साल\s+(?:का|की|पर)|हफ्ते\s+(?:का|की|पर)|दिन\s+(?:का|की|पर))(?![\p{L}\p{M}]))?""",
        RegexOption.IGNORE_CASE,
    )
    private val COMPOUND_CUE = Regex("""\b(?:compound|compounding)\b|(?<![\p{L}\p{M}])चक्रवृद्धि(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
    private val SIMPLE_CUE = Regex("""\bsimple\b|(?<![\p{L}\p{M}])साधारण(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
    private val OPEN_ENDED_TEXT_CUE = Regex(
        """\b(open[- ]?ended|open loan|open\s+type|no fixed(?:\s+due)?\s+date|no due date|without due date|anytime)\b|\bopen\b(?!\s+loans?\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val OPEN_ENDED_HINDI = listOf("अनिश्चित अवधि", "ओपन-एंडेड", "ओपन एंडेड", "कोई तय तिथि नहीं", "कोई अंतिम तिथि नहीं", "बिना अंतिम तिथि", "बिना तय तिथि")
    private val FIXED_TERM_TEXT_CUE = Regex(
        """\b(fixed[- ]?term|fixed loan|fixed due|make it fixed|it'?s fixed|only fixed)\b|\bfixed\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FIXED_TERM_HINDI_CUE = Regex("""(?<![\p{L}\p{M}])(?:नियत\s+अवधि|निश्चित\s+अवधि|फिक्स्ड)(?![\p{L}\p{M}])""")
    private val FULL_BASIS_CUE = Regex("""\b(full|entire|whole|original|pura|poora|puri|poori)\b""", RegexOption.IGNORE_CASE)
    private val FULL_BASIS_HINDI = listOf("पूरा", "पूरी", "कुल राशि", "मूल राशि")
    private val REMAINING_BASIS_CUE = Regex("""\b(remaining(?:\s+balance)?|partial(?:\s+amount)?|rest|reduced|baki|baaki|bacha|bache)\b""", RegexOption.IGNORE_CASE)
    private val REMAINING_BASIS_HINDI = listOf("बकाया", "बाकी", "शेष", "बचे")

    private val RATE_DAY = Regex("""\b(per\s*day|a\s*day|each\s*day|every\s*day|daily|per\s*din|har\s*din|din\s*(ka|ki|me|mein)|roz|rozana|rojana|prati\s*din)\b""", RegexOption.IGNORE_CASE)
    private val RATE_WEEK = Regex("""\b(per\s*week|a\s*week|each\s*week|every\s*week|weekly|har\s*(hafte|hafta|saptah)|(hafte|hafta)\s*(ka|ki)|prati\s*saptah)\b""", RegexOption.IGNORE_CASE)
    private val RATE_WEEK_HINDI = listOf("प्रति सप्ताह", "हर हफ्ते", "हर सप्ताह", "साप्ताहिक", "हफ्ते का", "हफ्ते की", "सप्ताह का")
    private val RATE_MONTH = Regex("""\b(per\s*month|a\s*month|each\s*month|every\s*month|monthly|har\s*(mahine|mahina|maheene|mahin)|(mahine|mahina|maheene)\s*(ka|ki)|prati\s*maah?)\b""", RegexOption.IGNORE_CASE)
    private val RATE_YEAR = Regex("""\b(per\s*year|a\s*year|each\s*year|every\s*year|yearly|annual|annually|per\s*annum|har\s*(saal|sal|varsh)|(saal|sal)\s*(ka|ki)|saalana|salana)\b""", RegexOption.IGNORE_CASE)
    private val RATE_DAY_HINDI = listOf("प्रति दिन", "प्रतिदिन", "हर दिन", "रोज़", "रोजाना", "रोज", "दैनिक", "दिन का", "दिन की")
    private val RATE_MONTH_HINDI = listOf("प्रति माह", "हर महीने", "हर माह", "मासिक", "महीने का", "महीने की")
    private val RATE_YEAR_HINDI = listOf("प्रति वर्ष", "हर साल", "सालाना", "वार्षिक", "साल का", "साल की")
    private val RATE_WORD = Regex("""(\b(rate|percent|percentage|dar|pratishat|parsent|persent|fisdi)\b|%)""", RegexOption.IGNORE_CASE)
    private val RATE_WORD_HINDI = listOf("दर", "प्रतिशत", "परसेंट", "पर्सेंट", "फ़ीसदी", "फीसदी")
    private val EARNING_CUE = Regex("""\b(getting|earn|earning|earned|earnings|income|kamai|kama\w*|milega|milta|milti|mil\s*raha|mil\s*rahi|receive|receiving|make|making)\b""", RegexOption.IGNORE_CASE)
    private val EARNING_HINDI = listOf("कमा", "कमाई", "आमदनी", "मिल रहा", "मिल रही", "मिलेगा", "मिलता")
}
