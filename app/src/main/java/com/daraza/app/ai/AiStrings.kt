package com.daraza.app.ai

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.util.DateFormatter
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Localized strings for Assistant messages, confirmation cards, query figures, and execution summaries.
 * English strings stay exact for compatibility; Hindi strings are returned when [AppLanguage.HINDI] is active.
 */
object AiStrings {
    fun tr(hi: Boolean, en: String, hindi: String): String = if (hi) hindi else en

    fun containsDevanagari(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    /**
     * True when [text] is written in Hindi rather than just embedding a Devanagari borrower name inside an English sentence.
     */
    fun isHindiSentence(text: String): Boolean {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val devWords = tokens.count { containsDevanagari(it) }
        if (devWords == 0) return false
        val latinWords = tokens.count { t -> t.any { it in 'a'..'z' || it in 'A'..'Z' } }
        return devWords >= 2 && devWords >= latinWords
    }

    fun date(d: LocalDate, hi: Boolean): String = DateFormatter.format(d, hi)

    fun rateLabel(rate: BigDecimal, period: InterestRatePeriod, customDays: Int?, hi: Boolean): String {
        val r = rate.stripTrailingZeros().toPlainString()
        if (!hi) {
            return when (period) {
                InterestRatePeriod.DAILY -> "$r% per day"
                InterestRatePeriod.WEEKLY -> "$r% per week"
                InterestRatePeriod.MONTHLY -> "$r% per month"
                InterestRatePeriod.QUARTERLY -> "$r% per 3 months"
                InterestRatePeriod.HALF_YEARLY -> "$r% per 6 months"
                InterestRatePeriod.YEARLY -> "$r% per year"
                InterestRatePeriod.CUSTOM -> "$r% every ${customDays ?: 0} days"
            }
        }
        return when (period) {
            InterestRatePeriod.DAILY -> "$r% प्रति दिन"
            InterestRatePeriod.WEEKLY -> "$r% प्रति सप्ताह"
            InterestRatePeriod.MONTHLY -> "$r% प्रति माह"
            InterestRatePeriod.QUARTERLY -> "$r% प्रति 3 माह"
            InterestRatePeriod.HALF_YEARLY -> "$r% प्रति 6 माह"
            InterestRatePeriod.YEARLY -> "$r% प्रति वर्ष"
            InterestRatePeriod.CUSTOM -> "$r% हर ${customDays ?: 0} दिन"
        }
    }

    fun interestTermsSummary(
        rate: BigDecimal,
        period: InterestRatePeriod,
        customDays: Int?,
        calc: InterestCalculationType,
        compounding: CompoundingFrequency,
        hi: Boolean,
    ): String {
        val base = rateLabel(rate, period, customDays, hi)
        return if (!hi) {
            base + if (calc == InterestCalculationType.COMPOUND) {
                ", compounded ${compounding.name.lowercase().replace('_', ' ')}"
            } else {
                ", simple"
            }
        } else {
            if (calc == InterestCalculationType.COMPOUND) {
                "$base, ${compoundingLabel(compounding, hi = true)} चक्रवृद्धि"
            } else {
                "$base, साधारण"
            }
        }
    }

    fun compoundingLabel(freq: CompoundingFrequency, hi: Boolean): String = if (!hi) {
        freq.name.lowercase().replace('_', ' ')
    } else {
        when (freq) {
            CompoundingFrequency.NONE -> "बिना चक्रवृद्धि"
            CompoundingFrequency.DAILY -> "दैनिक"
            CompoundingFrequency.WEEKLY -> "साप्ताहिक"
            CompoundingFrequency.MONTHLY -> "मासिक"
            CompoundingFrequency.QUARTERLY -> "तिमाही"
            CompoundingFrequency.HALF_YEARLY -> "छमाही"
            CompoundingFrequency.YEARLY -> "वार्षिक"
            CompoundingFrequency.ANNIVERSARY -> "वार्षिक (ऋण तिथि पर)"
        }
    }

    fun loanStatusLabel(status: LoanStatus, hi: Boolean): String = if (!hi) {
        status.name.lowercase()
    } else {
        when (status) {
            LoanStatus.ACTIVE -> "सक्रिय"
            LoanStatus.MATURED -> "आज देय"
            LoanStatus.OVERDUE -> "अतिदेय"
            LoanStatus.SETTLED -> "चुक्ता"
            LoanStatus.DRAFT -> "प्रारूप"
            LoanStatus.CANCELLED -> "रद्द"
        }
    }

    fun allocationPolicyLabel(policy: RepaymentAllocation, hi: Boolean): String = when (policy) {
        RepaymentAllocation.INTEREST_FIRST -> tr(hi, "interest-first", "पहले ब्याज, फिर मूलधन")
        RepaymentAllocation.PRINCIPAL_FIRST -> tr(hi, "principal-first", "पहले मूलधन, फिर ब्याज")
        RepaymentAllocation.PROPORTIONAL -> tr(hi, "proportional", "आनुपातिक")
    }

    fun domainError(err: DomainError, hi: Boolean): String {
        if (!hi) return err.message
        return when (err) {
            is DomainError.InvalidLoanAmount -> "कर्ज़ की राशि शून्य से अधिक (और मान्य सीमा के भीतर) होनी चाहिए।"
            is DomainError.InvalidRepaymentAmount -> "भुगतान की राशि शून्य से अधिक होनी चाहिए।"
            is DomainError.RepaymentExceedsBalance -> "भुगतान की राशि इस कर्ज़ के कुल बकाया से अधिक है।"
            DomainError.FinancialOverflow -> "यह राशि सुरक्षित गणना सीमा से बहुत अधिक है।"
            is DomainError.InvalidCurrency -> "${err.currencyCode} मुद्रा समर्थित नहीं है।"
            is DomainError.CurrencyMismatch -> "मुद्रा मेल नहीं खाती।"
            is DomainError.InvalidInterestRate -> "अमान्य ब्याज दर: ${err.reason}"
            is DomainError.InvalidInterestConfiguration -> "अमान्य ब्याज नियम: ${err.reason}"
            is DomainError.InvalidMaturityDate -> "अमान्य अंतिम तिथि: ${err.reason}"
            is DomainError.DateBeforeLendingDate -> "${date(err.date, true)}, कर्ज़ देने की तारीख ${date(err.lendingDate, true)} से पहले की है।"
            is DomainError.DateInFuture -> "${date(err.date, true)} भविष्य की तारीख है।"
            is DomainError.OutOfOrderEntry -> "तारीख ${date(err.date, true)} की प्रविष्टि ${date(err.latestEventDate, true)} के बाद नहीं जोड़ी जा सकती।"
            is DomainError.BorrowerArchived -> "यह उधारकर्ता संग्रहीत है।"
            is DomainError.LoanNotFound -> "यह कर्ज़ नहीं मिला।"
            is DomainError.LoanAlreadySettled -> "यह कर्ज़ पहले ही चुकता हो चुका है।"
            is DomainError.LoanNotActive -> "यह कर्ज़ सक्रिय नहीं है, इसलिए बदलाव नहीं हो सकता।"
            is DomainError.LoanHasFinancialHistory -> "इस कर्ज़ में पहले से भुगतान या समायोजन दर्ज हैं, इसलिए राशि और अंतिम तिथि नहीं बदली जा सकतीं।"
            is DomainError.ConcurrentModification -> "यह रिकॉर्ड अभी अपडेट हुआ था। कृपया फिर प्रयास करें।"
            is DomainError.DuplicateTransaction -> "यह लेन-देन पहले ही दर्ज हो चुका है।"
            else -> err.message
        }
    }
}
