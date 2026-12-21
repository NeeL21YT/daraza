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
        assertEquals(
            LocalDate.of(2027, 5, 17),
            EntityExtractor.resolveTextDate("अगर राहुल मुझे ₹2000 अभी दे दे तो मैं 17 तक कितना ब्याज मिलेगा", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 5, 1),
            EntityExtractor.resolveTextDate("1 मैं से कितना ब्याज", dec21),
        )
        // Normal pronoun "मैं" must never be rewritten to "मई".
        assertNull(EntityExtractor.resolveTextDate("मैं राहुल को 5000 दिए", dec21))
        assertNull(EntityExtractor.resolveTextDate("मैं 19 तारीख को ₹2000 दूंगा", dec21))
        assertNull(EntityExtractor.resolveTextDate("अगर मैं 17 तक लौटा दूं तो ₹2000", dec21))
        assertNull(EntityExtractor.resolveTextDate("मुझे मैं 5000 रुपये दिए", dec21))
    }

    @Test fun `extracts Hindi rate period across byaaj par har mahine`() {
        assertEquals(
            "3" to com.daraza.app.domain.model.InterestRatePeriod.MONTHLY,
            EntityExtractor.extractRateFromText("मैं रिया को ₹3000 उधार दिए 3% ब्याज पर हर महीने और वह मुझे लौटा देगी 10 जून 2027 को"),
        )
        assertEquals(
            "4" to null,
            EntityExtractor.extractRateFromText("मैं रिया को ₹2000 उधार दिए चार परसेंट ब्याज के"),
        )
        assertEquals(
            "5" to com.daraza.app.domain.model.InterestRatePeriod.YEARLY,
            EntityExtractor.extractRateFromText("5% ब्याज पर सालाना"),
        )
        assertEquals(
            "2" to com.daraza.app.domain.model.InterestRatePeriod.MONTHLY,
            EntityExtractor.extractRateFromText("2% पर हर महीने"),
        )
        assertEquals(
            "3" to com.daraza.app.domain.model.InterestRatePeriod.MONTHLY,
            EntityExtractor.extractRateFromText("give Riya 5000 3% month"),
        )
        assertEquals(
            "2" to com.daraza.app.domain.model.InterestRatePeriod.MONTHLY,
            EntityExtractor.extractRateFromText("Aman borrow 5000rs 2 per cent intrest month"),
        )
        assertEquals("Riya", EntityExtractor.extractBorrowerNameFromLoanText("so I want to give Riya Rs 3000 rupees at 4%"))
        assertEquals("Kavya", EntityExtractor.extractBorrowerNameFromLoanText("i give to Kavya 4000 ruppes 2% month"))
        assertEquals("Meena", EntityExtractor.extractBorrowerNameFromLoanText("Meena take 3000 from me 4% month"))
        assertEquals("Aman", EntityExtractor.extractBorrowerNameFromLoanText("Aman borrow 5000rs 2 per cent monthly open ended"))
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("Aman borrow 5000rs 2% month"))
        assertEquals(400_000L, EntityExtractor.extractExplicitRupeesPaise("i give to Kavya 4000 ruppes 2% month"))
        assertEquals(
            LocalDate.of(2027, 1, 1) to LocalDate.of(2027, 11, 27),
            EntityExtractor.resolveWhatIfTwoDatesFromText("spose Rahul pay 5000 Janury 1 what interest Novmber 27", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 10, 13),
            EntityExtractor.resolveTextDate("rahul intrest how much Octuber 13", dec21),
        )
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
        assertEquals(
            LocalDate.of(2026, 12, 23) to LocalDate.of(2027, 2, 21),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "agar Laxmi giving 1500 parso what interest after 2 month",
                dec21,
            ),
        )
        assertEquals(
            null to LocalDate.of(2027, 6, 17),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "What if Laxmi returns me 2000 rupees, how much interest I'll gain from her till June 17th 2027",
                LocalDate.of(2026, 12, 22),
            ),
        )
        assertEquals(
            null to LocalDate.of(2027, 6, 17),
            EntityExtractor.resolveWhatIfTwoDatesFromText(
                "अगर लक्ष्मी ₹2000 वापस कर दे तो 17 जून 2027 तक कितना ब्याज मिलेगा",
                LocalDate.of(2026, 12, 22),
            ),
        )
        assertEquals(
            LocalDate.of(2027, 6, 17),
            EntityExtractor.extractProjectionDateFromPrompt(
                "If Laxmi returns ₹2,000.00, when would the payment be made? I'll project interest up to 17 Jun 2027 from there.",
            ),
        )
        assertEquals(
            LocalDate.of(2027, 6, 17),
            EntityExtractor.extractProjectionDateFromPrompt(
                "यदि Laxmi ₹2,000.00 लौटाते हैं, तो यह भुगतान कब होगा? उसके बाद मैं 17 जून 2027 तक का ब्याज दिखाऊँगा।",
            ),
        )
    }

    @Test fun `detects foreign currency markers and unambiguous future repayment dates`() {
        assertEquals("USD", EntityExtractor.detectUnsupportedCurrency("I lent John $500 at 2% monthly"))
        assertEquals("DOLLARS", EntityExtractor.detectUnsupportedCurrency("John borrowed 500 dollars"))
        assertEquals("EUR", EntityExtractor.detectUnsupportedCurrency("lent €200 to Sam"))
        assertNull(EntityExtractor.detectUnsupportedCurrency("I lent Rahul ₹500 at 2% monthly"))
        assertNull(EntityExtractor.detectUnsupportedCurrency("I lent Rahul Rs 500 at 2% monthly"))
        assertNull(EntityExtractor.extractExplicitRupeesPaise("I lent John $500 at 2% monthly"))

        assertEquals(
            LocalDate.of(2026, 12, 22),
            EntityExtractor.resolveUnambiguousFutureDateFromText("Laxmi paid 500 tomorrow", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 1, 5),
            EntityExtractor.resolveUnambiguousFutureDateFromText("Laxmi paid 500 on 5 Jan 2027", dec21),
        )
        // Hindi "kal" is past in past-tense repayments ("kal diye"), so it must not trigger future-only override.
        assertNull(EntityExtractor.resolveUnambiguousFutureDateFromText("Laxmi ne kal 500 diye", dec21))

        assertEquals(
            "0" to null,
            EntityExtractor.extractRateFromText("मैंने रिया को ₹2000 उधार दिए कोई ब्याज नहीं लिया और वह मुझे अगले महीने ही लौटा देगी"),
        )
        assertEquals("0" to null, EntityExtractor.extractRateFromText("lent Mohan 3000 without interest"))
        assertEquals(
            LocalDate.of(2027, 1, 21),
            EntityExtractor.extractLoanDueDateFromText(
                "मैंने रिया को ₹2000 उधार दिए कोई ब्याज नहीं लिया और वह मुझे अगले महीने ही लौटा देगी",
                dec21,
                dec21,
            ),
        )

        // Hindi "<Name> ने मुझे/"" <Amount> लिए" + multi-loan splitting without splitting return clauses
        assertEquals("इंडिया", EntityExtractor.extractBorrowerNameFromLoanText("इंडिया ने मुझे ₹2000 लिए 3% ब्याज पर"))
        assertEquals("रेखा", EntityExtractor.extractBorrowerNameFromLoanText("रेखा ने ₹10000 लिए 8% ब्याज पर"))
        val splitHindi = EntityExtractor.extractMultipleLoanClauses(
            "इंडिया ने मुझे ₹2000 लिए 3% ब्याज पर और रेखा ने ₹10000 लिए 8% ब्याज पर",
            dec21,
        )
        assertEquals(2, splitHindi.size)
        assertEquals("इंडिया", splitHindi[0].borrowerName)
        assertEquals(200_000L, splitHindi[0].principalPaise)
        assertEquals("3", splitHindi[0].rate)
        assertEquals("रेखा", splitHindi[1].borrowerName)
        assertEquals(1_000_000L, splitHindi[1].principalPaise)
        assertEquals("8", splitHindi[1].rate)
        assertEquals(0, EntityExtractor.extractMultipleLoanClauses("मैंने रिया को ₹2000 उधार दिए और वह मुझे अगले महीने ही लौटा देगी", dec21).size)

        // Rural "रुपये सैकड़ा" / "रूपये सैकड़ा" + rate-stripping guard so "2 रुपये सैकड़ा" never overrides principal ₹5000.
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("5000 दिए दो रूपये सैकड़ा पर"))
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("5000 दिए 2 रुपये सैकड़ा पर"))
        assertEquals(500_000L, EntityExtractor.extractExplicitRupeesPaise("Karan ko 5000 diye 2 rupaye saikda par open"))
        assertEquals("2" to null, EntityExtractor.extractRateFromText("5000 दिए दो रूपये सैकड़ा पर"))
        assertEquals("2" to null, EntityExtractor.extractRateFromText("Karan ko 5000 diye 2 rupaye saikda par open"))
        assertTrue(EntityExtractor.userTextContainsRateOrDateOnly("दो रूपये सैकड़ा पर"))

        // Fractional Hindi rates + nukta normalization ("साढ़े तीन परसेंट हफ़्ते का", "फ़िक्स्ड", "फ़रवरी")
        assertEquals("3.5" to InterestRatePeriod.WEEKLY, EntityExtractor.extractRateFromText("साढ़े तीन परसेंट हफ़्ते का"))
        assertEquals("4.5" to null, EntityExtractor.extractRateFromText("साढ़े चार प्रतिशत"))
        assertEquals("2.25" to null, EntityExtractor.extractRateFromText("सवा दो परसेंट"))
        assertEquals("1.75" to null, EntityExtractor.extractRateFromText("पौने दो प्रतिशत"))
        assertEquals("6" to null, EntityExtractor.extractRateFromText("छे परसेंट"))
        assertEquals(LoanType.FIXED_TERM, EntityExtractor.parseLoanTypeFromText("फ़िक्स्ड लोन"))
        assertEquals(LocalDate.of(2027, 2, 15), EntityExtractor.resolveTextDate("15 फ़रवरी 2027", dec21))
        assertEquals(InterestRatePeriod.WEEKLY, EntityExtractor.parseRatePeriodOnlyFromText("हफ़्ते का"))

        // Recurring "हर 3 महीने" / "हर 15 दिन" rate intervals must NOT invent a FIXED_TERM due date.
        assertEquals("12" to InterestRatePeriod.QUARTERLY, EntityExtractor.extractRateFromText("12% हर 3 महीने ब्याज पर open"))
        assertNull(EntityExtractor.extractLoanDueDateFromText("12% हर 3 महीने ब्याज पर open", dec21, dec21))
        assertNull(EntityExtractor.extractLoanDueDateFromText("12% हर 15 दिन ब्याज पर open", dec21, dec21))
        assertEquals(LoanType.OPEN_ENDED, EntityExtractor.extractAll("राम को 5000 दिए 12% हर 3 महीने ब्याज पर open", dec21).loanType)

        // Comma-separated multi-loans (without dropping ", YYYY" years inside single-loan dates)
        val commaLoans = EntityExtractor.extractMultipleLoanClauses("अमित ने ₹2000 लिए 3% पर, रेखा ने ₹5000 लिए 4% पर", dec21)
        assertEquals(2, commaLoans.size)
        assertEquals("अमित" to 200_000L, commaLoans[0].borrowerName to commaLoans[0].principalPaise)
        assertEquals("रेखा" to 500_000L, commaLoans[1].borrowerName to commaLoans[1].principalPaise)
        assertEquals(0, EntityExtractor.extractMultipleLoanClauses("Amit ko 5000 diye 1 Jan, 2027 tak 3% par", dec21).size)

        // Two repayments in one message split cleanly across Hindi/Hinglish/English while skipping promises & what-ifs.
        val hindiRepays = EntityExtractor.extractMultipleRepaymentClauses("राहुल ने 1000 वापस किए और लक्ष्मी ने 500 दिए", dec21)
        assertEquals(2, hindiRepays.size)
        assertEquals("राहुल" to 100_000L, hindiRepays[0].borrowerName to hindiRepays[0].amountPaise)
        assertEquals("लक्ष्मी" to 50_000L, hindiRepays[1].borrowerName to hindiRepays[1].amountPaise)
        val enRepays = EntityExtractor.extractMultipleRepaymentClauses("Rahul paid 1000 and Laxmi paid 500", dec21)
        assertEquals(2, enRepays.size)
        assertEquals("Rahul" to 100_000L, enRepays[0].borrowerName to enRepays[0].amountPaise)
        assertEquals("Laxmi" to 50_000L, enRepays[1].borrowerName to enRepays[1].amountPaise)
        assertEquals(0, EntityExtractor.extractMultipleRepaymentClauses("राहुल कल 1000 लौटा देगा और लक्ष्मी परसों 500 देगी", dec21).size)

        // Negated-then-positive contrast what-if picks the payment month (Feb), not the skipped month (Jan).
        assertEquals(
            LocalDate.of(2027, 2, 28) to null,
            EntityExtractor.resolveWhatIfTwoDatesFromText("if Rekha doesn't pay in Jan but pays 2000 in Feb", dec21),
        )
        assertEquals(
            LocalDate.of(2027, 2, 28) to LocalDate.of(2027, 6, 30),
            EntityExtractor.resolveWhatIfTwoDatesFromText("if Rekha doesn't pay in Jan but pays 2000 in Feb, how much interest by June 2027", dec21),
        )
    }
}

