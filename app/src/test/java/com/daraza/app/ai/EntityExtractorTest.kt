package com.daraza.app.ai

import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.query.InterestUnit
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntityExtractorTest {
    private val dec21 = LocalDate.of(2026, 12, 21)

    @Test fun `normalizes Devanagari numerals and parses rupee amounts accurately`() {
        assertEquals("5000", EntityExtractor.normalizeDigits("५०००"))
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("Rahul ko paanch hazaar diye"))
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("राहुल को ५००० दिए"))
        assertEquals(200_000L, EntityExtractor.extractExplicitRupeesPaise("Munch took ₹2,000.00 from me"))
        assertEquals(25_000_000L, EntityExtractor.extractExplicitRupeesPaise("Amit ko 2.5 lakh udhaar diye"))
        assertEquals(150_000L, EntityExtractor.extractExplicitRupeesPaise("1.5k returned today"))
        assertNull(EntityExtractor.extractExplicitRupeesPaise("on June 2027 at 5%"))
        assertTrue(EntityExtractor.userTextContainsRateOrDateOnly("5% per month due 1 Nov 2027"))
        assertFalse(EntityExtractor.userTextContainsRateOrDateOnly("₹2000 at 5%"))
    }

    @Test fun `extracts interest rates periods calculation types and loan terms`() {
        assertEquals("1" to null, EntityExtractor.extractRateFromText("ek percent byaaj per"))
        assertEquals("4" to null, EntityExtractor.extractRateFromText("चार परसेंट ब्याज के"))
        assertEquals("4" to InterestRatePeriod.MONTHLY, EntityExtractor.extractRateFromText("चार परसेंट मासिक ब्याज पर"))
        assertEquals("5" to InterestRatePeriod.YEARLY, EntityExtractor.extractRateFromText("5 फ़ीसदी सालाना"))
        assertEquals("5" to InterestRatePeriod.MONTHLY, EntityExtractor.extractRateFromText("5% per month"))
        assertEquals("12" to InterestRatePeriod.YEARLY, EntityExtractor.extractRateFromText("12% saalana"))
        assertEquals("2" to InterestRatePeriod.DAILY, EntityExtractor.extractRateFromText("2% roz ka"))
        assertEquals(InterestRatePeriod.QUARTERLY, EntityExtractor.parseRatePeriodOnlyFromText("quarterly"))
        assertEquals(InterestCalculationType.COMPOUND, EntityExtractor.parseInterestTypeFromText("चक्रवृद्धि ब्याज"))
        assertEquals(InterestCalculationType.SIMPLE, EntityExtractor.parseInterestTypeFromText("simple interest"))
        assertEquals(CompoundingFrequency.HALF_YEARLY, EntityExtractor.parseCompoundingFromText("half yearly"))
        assertEquals(LoanType.FIXED_TERM, EntityExtractor.parseLoanTypeFromText("निश्चित अवधि वाला"))
        assertEquals(LoanType.OPEN_ENDED, EntityExtractor.parseLoanTypeFromText("open-ended loan"))
        assertEquals(InterestPrincipalBasis.FULL_PRINCIPAL, EntityExtractor.parsePrincipalBasisFromText("पूरी मूल राशि पर"))
        assertEquals(InterestPrincipalBasis.REMAINING_PRINCIPAL, EntityExtractor.parsePrincipalBasisFromText("remaining balance"))
    }

    @Test fun `extracts earning rate units across English Hindi and Hinglish`() {
        assertEquals(InterestUnit.DAY, EntityExtractor.rateUnitIn("how much interest per day from Laxmi"))
        assertEquals(InterestUnit.WEEK, EntityExtractor.rateUnitIn("हर हफ्ते कितना ब्याज"))
        assertEquals(InterestUnit.MONTH, EntityExtractor.rateUnitIn("per month kitna milega"))
        assertEquals(InterestUnit.YEAR, EntityExtractor.rateUnitIn("Amit ka saalana byaaj"))
        assertTrue(EntityExtractor.mentionsRateWord("what is the interest rate per month"))
        assertTrue(EntityExtractor.looksLikeEarningQuery("how much will I earn"))
    }

    @Test fun `parses ISO DMY Hinglish Hindi and relative month dates deterministically`() {
        assertEquals(LocalDate.of(2027, 11, 1), EntityExtractor.resolveTextDate("ek November 2027", dec21))
        assertEquals(LocalDate.of(2027, 6, 1), EntityExtractor.resolveTextDate("1 June 2027", dec21))
        assertEquals(LocalDate.of(2027, 8, 1), EntityExtractor.resolveTextDate("एक अगस्त 2027", dec21))
        assertEquals(LocalDate.of(2027, 1, 1), EntityExtractor.resolveTextDate("next month first day", dec21))
        assertEquals(LocalDate.of(2027, 1, 1), EntityExtractor.resolveTextDate("first day of next month", dec21))
        assertEquals(LocalDate.of(2027, 1, 1), EntityExtractor.resolveTextDate("अगले महीने की पहली तारीख", dec21))
        assertEquals(LocalDate.of(2027, 1, 31), EntityExtractor.resolveTextDate("end of next month", dec21))
        assertEquals(LocalDate.of(2027, 1, 21), EntityExtractor.resolveTextDate("अगले महीने ही लौटा देगा", dec21))
        // Lowercase modal "may" never turns into May 31st; "may 2027" does.
        assertNull(EntityExtractor.resolveTextDate("that may be late", dec21))
        assertEquals(LocalDate.of(2027, 5, 31), EntityExtractor.resolveTextDate("by May 2027", dec21))
        assertTrue(EntityExtractor.hasVagueMonthWithoutDay("paid last month"))
        assertFalse(EntityExtractor.hasVagueMonthWithoutDay("paid end of this month"))
    }

    @Test fun `extracts surface borrower names without speaker or non-name words`() {
        assertEquals("Riya", EntityExtractor.stripSpeakerWords("Maine Riya"))
        assertEquals("Munch", EntityExtractor.extractBorrowerNameFromLoanText("Munch took 2000 rupees from me at 5%"))
        assertEquals("Munch", EntityExtractor.extractBorrowerNameFromLoanText("I gave 2000 rupees to Munch at 5%"))
        assertEquals("मंथ्स", EntityExtractor.extractBorrowerNameFromLoanText("मंथ्स ने मेरे से ₹2000 लिए 5% ब्याज पर"))
        assertEquals("Rekha", EntityExtractor.extractBorrowerNameFromLoanText("Maine Rekha ko ek percent byaaj per ₹2000 diye"))
        assertEquals("Amit", EntityExtractor.extractSubjectNameFromStatement("Amit ne 1000 wapas kiye"))
    }

    @Test fun `extracts granted loan terms rate for month compound interest and return date`() {
        val phrase = "I granted loan to Riya at rupees 5000 at 3% interest for month it's a compound interest and she will return it to me at 17th June 2027"
        val res = EntityExtractor.extractAll(phrase, today = dec21)
        assertEquals("Riya", res.borrowerSurfaceName)
        assertEquals(500_000L, res.amountPaise)
        assertEquals("3", res.rate)
        assertEquals(InterestRatePeriod.MONTHLY, res.ratePeriod)
        assertEquals(InterestCalculationType.COMPOUND, res.interestType)
        assertNull(EntityExtractor.parseExplicitCompoundingInStatement(phrase))
        assertEquals(CompoundingFrequency.QUARTERLY, EntityExtractor.parseExplicitCompoundingInStatement("$phrase compounded quarterly"))
        assertEquals(LoanType.FIXED_TERM, res.loanType)
        assertEquals(LocalDate.of(2027, 6, 17), res.dueDate)
    }

    @Test fun `extractAll builds a unified typed snapshot for due dates and return dates`() {
        val loanRes = EntityExtractor.extractAll(
            "Munch took 2000 rupees from me at 5% per month and he will return it on the next month first day",
            today = dec21,
        )
        assertEquals("Munch", loanRes.borrowerSurfaceName)
        assertEquals(200_000L, loanRes.amountPaise)
        assertEquals("5", loanRes.rate)
        assertEquals(InterestRatePeriod.MONTHLY, loanRes.ratePeriod)
        assertEquals(LoanType.FIXED_TERM, loanRes.loanType)
        assertEquals(LocalDate.of(2027, 1, 1), loanRes.dueDate)
        assertTrue(loanRes.hasDateOrDurationCue)
    }

    @Test fun `extracts pure Hindi loan type terms`() {
        val openRes = EntityExtractor.extractAll("रिया को ५००० दिए २% प्रति माह पर अनिश्चित अवधि", today = dec21)
        assertEquals(LoanType.OPEN_ENDED, openRes.loanType)

        val fixedRes = EntityExtractor.extractAll("रिया को ५००० दिए २% प्रति माह पर नियत अवधि १० मार्च २०२७", today = dec21)
        assertEquals(LoanType.FIXED_TERM, fixedRes.loanType)
        assertEquals(LocalDate.of(2027, 3, 10), fixedRes.dueDate)
    }

    @Test fun `parses Hindi month-before-day dates without breaking month-year`() {
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("मुझे राहुल से कितना ब्याज मिलेगा अगर अक्टूबर 13 तारीख तक", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("अक्टूबर की 13 तारीख तक", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("अक्टूबर तेरह तारीख तक", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("अक्टूबर १३ तारीख तक", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("अक्टूबर 13 तारीख 2027 तक", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 31),
            EntityExtractor.resolveTextDate("अक्टूबर 2027 तक", dec21),
        )
        assertFalse(EntityExtractor.hasVagueMonthWithoutDay("अक्टूबर 13 तारीख तक"))
    }

    @Test fun `recovers Hindi ASR homophone मैं for मई only in unambiguous date contexts`() {
        assertEquals(
            LocalDate.of(2027, 5, 19),
            EntityExtractor.resolveTextDate("मुझे मैं 19 तारीख तक राहुल से कितना ब्याज मिलेगा", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 5, 19),
            EntityExtractor.resolveTextDate("19 मैं तक कितना ब्याज मिलेगा", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 5, 31),
            EntityExtractor.resolveTextDate("मैं 2027 तक", dec21),
        )
        // Normal pronoun "मैं" must never be rewritten to "मई".
        assertNull(EntityExtractor.resolveTextDate("मैं राहुल को 5000 दिए", dec21))
        assertNull(EntityExtractor.resolveTextDate("मैं 19 तारीख को ₹2000 दूंगा", dec21))
        assertNull(EntityExtractor.resolveTextDate("मुझे मैं 5000 रुपये दिए", dec21))
    }

    @Test fun `resolves two-date what-if repayment and projection dates`() {
        assertEquals(
            dec21 to LocalDate.of(2027, 3, 17),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "अगर राहुल मुझे ₹2000 अभी दे दे और तो मुझे मार्च 17 तक कितना ब्याज मिलेगा",
                dec21,
            ),
        )
        assertEquals(
            dec21 to LocalDate.of(2027, 3, 17),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "If Rahul pays ₹2000 today, how much interest by 17 Mar 2027?",
                dec21,
            ),
        )
        assertEquals(
            LocalDate.of(2027, 1, 1) to LocalDate.of(2027, 11, 27),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "what if Rahul give me rupees 5000 on January 1st and what will be the interest on November 27",
                dec21,
            ),
        )
        assertEquals(
            LocalDate.of(2027, 1, 15) to LocalDate.of(2027, 3, 17),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "If Rahul pays ₹2000 on 15 Jan 2027, how much interest by 17 Mar 2027?",
                dec21,
            ),
        )
        assertEquals(
            LocalDate.of(2027, 3, 17) to null,
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "What if Rahul returns ₹2000 on 17 Mar 2027?",
                dec21,
            ),
        )
        // "अभी तक" means "so far", not paying right now.
        assertEquals(
            LocalDate.of(2027, 3, 17) to null,
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "अगर राहुल अभी तक 17 मार्च को ₹2000 दे",
                dec21,
            ),
        )
    }
}

