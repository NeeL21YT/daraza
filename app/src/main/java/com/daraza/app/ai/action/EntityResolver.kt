package com.daraza.app.ai.action

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.isOpen
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr

/**
 * Owns borrower and loan lookup/disambiguation against [LedgerGateway] and [NameMatcher].
 * Never silently selects between similar or multiple matching borrowers, and keeps all repository
 * reads behind [LedgerGateway].
 */
class EntityResolver(private val ledger: LedgerGateway) {

    sealed interface BorrowerResolution {
        data class Existing(val summary: BorrowerSummary, val quality: NameMatcher.Quality = NameMatcher.Quality.EXACT) : BorrowerResolution
        data class New(val name: String) : BorrowerResolution
        data class Stop(val understanding: Understanding) : BorrowerResolution
    }

    sealed interface QueryTarget {
        data object Portfolio : QueryTarget
        data class Single(val interpretation: Interpretation) : QueryTarget
        data class Multiple(val borrowerIds: List<String>) : QueryTarget
    }

    suspend fun needsBorrower(
        i: Interpretation,
        hi: Boolean,
        userText: String = "",
        then: suspend (BorrowerSummary) -> Understanding,
    ): Understanding =
        if (i.entities.borrowerName == null && i.resolvedBorrowerId == null) {
            clarifyMissingField(i, "borrower_name", AiStrings.tr(hi, "Which borrower do you mean?", "आप किस उधारकर्ता की बात कर रहे हैं?"))
        } else {
            withBorrower(i, mutating = false, hi = hi, userText = userText, then = then)
        }

    suspend fun withBorrower(
        i: Interpretation,
        mutating: Boolean,
        hi: Boolean,
        userText: String = "",
        then: suspend (BorrowerSummary) -> Understanding,
    ): Understanding =
        when (val r = resolveBorrower(i, mutating, allowNew = false, hi = hi, userText = userText)) {
            is BorrowerResolution.Existing -> then(r.summary)
            is BorrowerResolution.Stop -> r.understanding
            is BorrowerResolution.New -> error("unreachable")
        }

    /**
     * Resolves an extracted borrower reference against ledger records.
     * One exact/partial match proceeds; multiple matches or fuzzy/cross-script near misses ask for clarification.
     */
    suspend fun resolveBorrower(
        i: Interpretation,
        mutating: Boolean,
        allowNew: Boolean,
        hi: Boolean,
        userText: String = "",
    ): BorrowerResolution {
        val borrowers = ledger.portfolio().borrowers.filter { !mutating || !it.borrower.isArchived }
        if (i.resolvedBorrowerId == IntentValidator.NEW_BORROWER && allowNew) {
            i.entities.borrowerName?.let { return BorrowerResolution.New(it.trim()) }
        }
        i.resolvedBorrowerId?.let { id ->
            borrowers.firstOrNull { it.borrower.id == id }?.let { return BorrowerResolution.Existing(it, NameMatcher.Quality.EXACT) }
        }
        val name = i.entities.borrowerName?.trim()?.takeIf { it.isNotEmpty() }
            ?: return BorrowerResolution.Stop(clarifyMissingField(i, "borrower_name", AiStrings.tr(hi, "Who is this for?", "यह किसके लिए है?")))
        val match = NameMatcher.find(name, borrowers.map { it.borrower.id to it.borrower.name })
        val byId = borrowers.associateBy { it.borrower.id }
        fun describe(b: BorrowerSummary): String = buildString {
            append(b.borrower.name)
            b.borrower.phoneNumber?.takeIf { it.length >= 4 }?.let { append(" · …").append(it.takeLast(4)) }
            if (b.openLoanCount > 0) append(AiStrings.tr(hi, " · owes ", " · बकाया ")).append(b.totalOutstanding.formatInr())
            else append(AiStrings.tr(hi, " · no open loans", " · कोई सक्रिय कर्ज़ नहीं"))
        }
        if (match.crossScript && allowNew && match.quality != NameMatcher.Quality.NONE) {
            val question = if (match.ids.size == 1) {
                val existingName = byId.getValue(match.ids[0]).borrower.name
                AiStrings.tr(
                    hi,
                    "I found \"$existingName\" in your ledger (matching \"$name\"). Should I use this existing borrower or add \"$name\" as a new one?",
                    "आपके खाते में \"$existingName\" मिला (\"$name\" से मिलता हुआ)। क्या मैं इसी मौजूदा उधारकर्ता को चुनूँ या \"$name\" को नया उधारकर्ता जोड़ूँ?",
                )
            } else {
                AiStrings.tr(
                    hi,
                    "I found ${match.ids.size} existing borrowers matching \"$name\". Which one do you mean, or is this a new borrower?",
                    "\"$name\" से मिलते ${match.ids.size} मौजूदा उधारकर्ता मिले। आप किसे चुनना चाहते हैं, या यह नया उधारकर्ता है?",
                )
            }
            return BorrowerResolution.Stop(
                Understanding.Clarify(
                    question,
                    match.ids.take(4).map { id ->
                        Choice("${AiStrings.tr(hi, "Use existing: ", "मौजूदा चुनें: ")}${describe(byId.getValue(id))}", i.copy(resolvedBorrowerId = id))
                    } + Choice(
                        AiStrings.tr(hi, "No, add \"$name\" as a new borrower", "नहीं, \"$name\" को नए उधारकर्ता के रूप में जोड़ें"),
                        i.copy(resolvedBorrowerId = IntentValidator.NEW_BORROWER),
                    ),
                ),
            )
        }
        return when (match.quality) {
            NameMatcher.Quality.EXACT, NameMatcher.Quality.PARTIAL -> when (match.ids.size) {
                1 -> BorrowerResolution.Existing(byId.getValue(match.ids[0]), match.quality)
                else -> BorrowerResolution.Stop(
                    Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "You have ${match.ids.size} borrowers matching \"$name\". Which one do you mean?",
                            "\"$name\" नाम से मिलते ${match.ids.size} उधारकर्ता हैं। आप किसकी बात कर रहे हैं?",
                        ),
                        match.ids.map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) },
                    ),
                )
            }
            NameMatcher.Quality.FUZZY -> {
                val prompt = if (match.ids.size == 1) {
                    val candidateName = byId.getValue(match.ids[0]).borrower.name
                    AiStrings.tr(
                        hi,
                        "No user named \"$name\" found. Did you mean $candidateName?",
                        "\"$name\" नाम का कोई व्यक्ति नहीं मिला। क्या आपका मतलब $candidateName से था?",
                    )
                } else {
                    AiStrings.tr(
                        hi,
                        "No user named \"$name\" found. Did you mean one of these?",
                        "\"$name\" नाम का कोई व्यक्ति नहीं मिला। क्या आपका मतलब इनमें से किसी से था?",
                    )
                }
                BorrowerResolution.Stop(
                    Understanding.Clarify(
                        prompt,
                        match.ids.take(4).map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) } +
                            if (allowNew) listOf(Choice(AiStrings.tr(hi, "No, add \"$name\" as a new borrower", "नहीं, \"$name\" को नए उधारकर्ता के रूप में जोड़ें"), i.copy(resolvedBorrowerId = IntentValidator.NEW_BORROWER))) else emptyList(),
                    ),
                )
            }
            NameMatcher.Quality.NONE -> when {
                allowNew -> BorrowerResolution.New(name)
                userText.isNotBlank() -> {
                    val parsedRate = EntityExtractor.extractRateFromText(userText)
                    val parsedDue = EntityExtractor.extractLoanDueDateFromText(userText, ledger.today, ledger.today)
                    val parsedLoanType = if (parsedDue != null) LoanType.FIXED_TERM else i.entities.loanType ?: EntityExtractor.parseLoanTypeFromText(userText)
                    val resolvedInterestType = i.entities.interestType ?: EntityExtractor.parseInterestTypeFromText(userText)
                    val resolvedCompounding = if (resolvedInterestType == com.daraza.app.domain.model.InterestCalculationType.COMPOUND) {
                        i.entities.compounding ?: EntityExtractor.parseExplicitCompoundingInStatement(userText)
                    } else {
                        null
                    }
                    val createLoanChoice = Choice(
                        AiStrings.tr(hi, "Create a new loan for \"$name\"", "\"$name\" के लिए नया कर्ज़ बनाएँ"),
                        Interpretation(
                            IntentType.CREATE_LOAN,
                            Entities(
                                borrowerName = name,
                                principalPaise = i.entities.principalPaise ?: i.entities.amountPaise ?: EntityExtractor.extractExplicitRupeesPaise(userText),
                                rate = i.entities.rate ?: parsedRate?.first,
                                ratePeriod = i.entities.ratePeriod ?: parsedRate?.second,
                                interestType = resolvedInterestType,
                                compounding = resolvedCompounding,
                                loanType = parsedLoanType,
                                maturityDate = i.entities.maturityDate ?: parsedDue?.toString(),
                            ),
                            resolvedBorrowerId = IntentValidator.NEW_BORROWER,
                        ),
                    )
                    val addBorrowerChoice = Choice(
                        AiStrings.tr(hi, "Add \"$name\" as a new borrower", "\"$name\" को नए उधारकर्ता के रूप में जोड़ें"),
                        Interpretation(IntentType.ADD_BORROWER, Entities(borrowerName = name, phoneNumber = i.entities.phoneNumber)),
                    )
                    BorrowerResolution.Stop(
                        Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "I couldn't find a borrower named \"$name\" in your ledger. Would you like to add \"$name\" as a new borrower or create a new loan?",
                                "आपके खाते में \"$name\" नाम का कोई उधारकर्ता नहीं मिला। क्या आप \"$name\" को नया उधारकर्ता जोड़ना या नया कर्ज़ बनाना चाहते हैं?",
                            ),
                            listOf(createLoanChoice, addBorrowerChoice),
                        ),
                    )
                }
                else -> BorrowerResolution.Stop(Understanding.Reject(AiStrings.tr(hi, "I couldn't find a borrower named \"$name\" in your ledger.", "आपके खाते में \"$name\" नाम का कोई उधारकर्ता नहीं मिला।")))
            }
        }
    }

    suspend fun chooseLoan(
        i: Interpretation,
        bs: BorrowerSummary,
        open: Boolean,
        emptyOpenMessage: String? = null,
        hi: Boolean = false,
        onLoan: suspend (LoanSummary) -> Understanding,
    ): Understanding {
        val loans = bs.loans.filter { if (open) it.isOpen else it.status.countsInTotalsPublic() }
        i.resolvedLoanId?.let { id -> loans.firstOrNull { it.loan.id == id }?.let { return onLoan(it) } }
        return when {
            loans.isEmpty() -> Understanding.Reject(
                if (open) emptyOpenMessage ?: AiStrings.tr(hi, "${bs.borrower.name} has no open loans, so there is nothing to repay.", "${bs.borrower.name} का कोई सक्रिय कर्ज़ नहीं है।")
                else AiStrings.tr(hi, "${bs.borrower.name} has no loans yet.", "${bs.borrower.name} का अभी कोई कर्ज़ नहीं है।"),
            )
            loans.size == 1 -> onLoan(loans[0])
            else -> Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "${bs.borrower.name} has ${loans.size} ${if (open) "open " else ""}loans. Which one do you mean?",
                    "${bs.borrower.name} के ${loans.size} ${if (open) "सक्रिय " else ""}कर्ज़ हैं। आप किस कर्ज़ की बात कर रहे हैं?",
                ),
                loans.sortedBy { it.loan.lendingDate }.map { l ->
                    Choice(
                        AiStrings.tr(
                            hi,
                            "${l.loan.principal.formatInr()} lent ${DateFormatter.format(l.loan.lendingDate)} · owes ${l.outstanding.formatInr()}",
                            "${DateFormatter.format(l.loan.lendingDate, true)} को ${l.loan.principal.formatInr()} · बकाया ${l.outstanding.formatInr()}",
                        ),
                        i.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = l.loan.id),
                    )
                },
            )
        }
    }

    suspend fun resolveQueryScope(
        i: Interpretation,
        userText: String,
        priorUserText: String,
        allowCarryover: Boolean,
        hasAllLoans: Boolean,
        stripPortfolioCarryover: (Interpretation, String) -> Interpretation,
    ): QueryTarget {
        val explicitMulti = explicitMultipleBorrowerIds(userText, i.entities.borrowerName)
        if (explicitMulti.size >= 2) return QueryTarget.Multiple(explicitMulti)
        val stripped = stripPortfolioCarryover(i, userText)
        // If userText explicitly names a different active borrower than stale LLM entity (e.g. replying "Laxmi" after "Lakshmi"), trust userText.
        val clearedIfCorrection = overrideStaleUnmatchedBorrower(stripped, userText)
        val fromCurrent = recoverExplicitBorrower(clearedIfCorrection, userText, hasAllLoans)
        if (fromCurrent.entities.borrowerName != null || fromCurrent.resolvedBorrowerId != null) return QueryTarget.Single(fromCurrent)
        if (!allowCarryover || priorUserText.isBlank()) return QueryTarget.Portfolio
        if (hasAllLoans) return QueryTarget.Portfolio
        val priorMulti = explicitMultipleBorrowerIds(priorUserText, null)
        if (priorMulti.size >= 2) return QueryTarget.Multiple(priorMulti)
        val fromPrior = recoverExplicitBorrower(fromCurrent, priorUserText, hasAllLoans = false)
        return if (fromPrior.entities.borrowerName != null || fromPrior.resolvedBorrowerId != null) QueryTarget.Single(fromPrior) else QueryTarget.Portfolio
    }

    suspend fun overrideStaleUnmatchedBorrower(i: Interpretation, userText: String): Interpretation {
        val entityName = i.entities.borrowerName?.trim().takeIf { !it.isNullOrEmpty() } ?: return i
        if (userText.isBlank() || NameMatcher.mentionsBorrower(userText, entityName)) return i
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val textWords = NameMatcher.normalize(userText).split(' ').filter { it.length >= 3 }.toSet()
        val userMentionsReal = active.any { b ->
            NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }.any { bw ->
                bw in textWords || (bw.length >= 4 && textWords.any { tw -> tw.length >= 4 && NameMatcher.phoneticKey(tw) == NameMatcher.phoneticKey(bw) })
            }
        }
        return if (userMentionsReal) i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null) else i
    }

    suspend fun looksLikeSingleBorrowerCorrection(
        i: Interpretation,
        userText: String,
        priorUserText: String,
        blockedByNewOrEdit: Boolean,
    ): Boolean {
        if (priorUserText.isBlank() || userText.isBlank() || blockedByNewOrEdit) return false
        val words = userText.trim().split(Regex("\\s+"))
        if (words.size > 4) return false
        if (i.resolvedBorrowerId != null) return true
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val textWords = NameMatcher.normalize(userText).split(' ').filter { it.length >= 3 }.toSet()
        return active.any { b ->
            NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }.any { it in textWords }
        }
    }

    suspend fun explicitMultipleBorrowerIds(userText: String, entityBorrowerName: String?): List<String> {
        val combined = listOf(userText, entityBorrowerName.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isBlank()) return emptyList()
        val normCombined = NameMatcher.normalize(combined)
        val availableWords = normCombined.split(' ').filter { it.length >= 3 }.toMutableSet()
        val hasDevanagari = combined.any { it in '\u0900'..'\u097F' }
        val active = ledger.portfolio().borrowers
            .filter { !it.borrower.isArchived }
            .sortedByDescending { NameMatcher.normalize(it.borrower.name).length }

        val tokenToIds = LinkedHashMap<String, MutableList<String>>()
        val matchedIds = HashSet<String>()
        for (b in active) {
            val normName = NameMatcher.normalize(b.borrower.name)
            if (normName.isNotBlank() && Regex("""\b${Regex.escape(normName)}\b""").containsMatchIn(normCombined)) {
                tokenToIds.getOrPut(normName) { ArrayList() }.add(b.borrower.id)
                matchedIds += b.borrower.id
                availableWords.removeAll(normName.split(' ').toSet())
            }
        }
        for (b in active) {
            if (b.borrower.id in matchedIds) continue
            val normName = NameMatcher.normalize(b.borrower.name)
            val nameWords = normName.split(' ').filter { it.length >= 3 }
            val matchedWord = nameWords.firstOrNull { it in availableWords }
            val key = when {
                matchedWord != null -> matchedWord
                hasDevanagari && NameMatcher.mentionsBorrower(combined, b.borrower.name) -> normName
                else -> null
            } ?: continue
            tokenToIds.getOrPut(key) { ArrayList() }.add(b.borrower.id)
        }
        val unique = tokenToIds.values.mapNotNull { it.singleOrNull() }.distinct()
        return if (unique.size >= 2) unique else emptyList()
    }

    /** Recovers an explicitly named active borrower when omitted by the model, preferring exact full-name matches. */
    suspend fun recoverExplicitBorrower(i: Interpretation, userText: String, hasAllLoans: Boolean = false): Interpretation {
        if (i.entities.borrowerName != null || i.resolvedBorrowerId != null || userText.isBlank()) return i
        if (hasAllLoans) return i
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val normUser = NameMatcher.normalize(userText)
        val textWords = normUser.split(' ').toSet()
        val matched = active.filter { b ->
            val nameWords = NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }
            nameWords.any { it in textWords } ||
                (userText.any { it in '\u0900'..'\u097F' } && NameMatcher.mentionsBorrower(userText, b.borrower.name))
        }
        val exactFull = if (matched.size > 1) {
            matched.filter { b ->
                val bn = NameMatcher.normalize(b.borrower.name)
                bn.isNotBlank() && Regex("""\b${Regex.escape(bn)}\b""").containsMatchIn(normUser)
            }.takeIf { it.isNotEmpty() } ?: matched
        } else matched
        return when {
            exactFull.size == 1 -> i.copy(resolvedBorrowerId = exactFull.single().borrower.id)
            exactFull.size > 1 -> {
                val token = exactFull.firstNotNullOfOrNull { b ->
                    NameMatcher.normalize(b.borrower.name).split(' ').firstOrNull { it.length >= 3 && it in textWords }
                }
                if (token != null) i.copy(entities = i.entities.copy(borrowerName = token)) else i
            }
            else -> {
                // Phonetic word match (e.g. ASR transcribed "Laxmi" as "Lakshmi"): keep the spoken word so withBorrower asks "Did you mean Laxmi?".
                val phoneticToken = userText.trim().split(Regex("\\s+")).firstOrNull { rawWord ->
                    val cleaned = NameMatcher.normalize(rawWord)
                    cleaned.length >= 4 && active.any { b ->
                        NameMatcher.normalize(b.borrower.name).split(' ').any { bw -> bw.length >= 4 && NameMatcher.phoneticKey(cleaned) == NameMatcher.phoneticKey(bw) }
                    }
                }?.let { NameMatcher.normalize(it).replaceFirstChar { ch -> ch.uppercase() } }
                if (phoneticToken != null) i.copy(entities = i.entities.copy(borrowerName = phoneticToken)) else i
            }
        }
    }

    suspend fun activeBorrowers(includeArchived: Boolean = false): List<BorrowerSummary> =
        ledger.portfolio().borrowers.filter { includeArchived || !it.borrower.isArchived }

    suspend fun hasDifferentExistingBorrower(userText: String, pending: ProposedAction): Boolean {
        val pendingName = when (pending) {
            is CreateLoanAction -> pending.borrowerName
            is RecordRepaymentAction -> pending.borrowerName
            is EditLoanAction -> pending.borrowerName
            is AddBorrowerAction -> pending.name
        }
        return activeBorrowers().any {
            NameMatcher.mentionsBorrower(userText, it.borrower.name) &&
                NameMatcher.normalize(it.borrower.name) != NameMatcher.normalize(pendingName)
        }
    }

    companion object {
        fun nameAppearsIn(text: String, name: String): Boolean {
            if (text.isBlank()) return false
            if (NameMatcher.mentionsBorrower(text, name)) return true
            val words = NameMatcher.normalize(text).split(' ').filter { it.isNotBlank() }
            return NameMatcher.normalize(name).split(' ').filter { it.length >= 3 }.any { nw ->
                nw in words || (nw.length >= 4 && words.any { w -> w.length >= 4 && NameMatcher.phoneticKey(w) == NameMatcher.phoneticKey(nw) })
            }
        }
    }
}

internal fun LoanStatus.countsInTotalsPublic(): Boolean = this != LoanStatus.DRAFT && this != LoanStatus.CANCELLED

internal fun clarifyMissingField(i: Interpretation, field: String, fallback: String): Understanding {
    val modelQuestion = i.clarificationQuestion
    val modelAskedThis = i.missingFields.any { it.equals(field, ignoreCase = true) } ||
        (field == "interest_period" && i.missingFields.any { it.contains("period", true) })
    return Understanding.Clarify(if (modelQuestion != null && modelAskedThis && i.missingFields.size <= 1) modelQuestion else fallback)
}

