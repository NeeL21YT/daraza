package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.validation.BorrowerValidator
import com.daraza.app.domain.validation.InterestConfigurationValidator
import com.daraza.app.domain.validation.LoanValidator
import com.daraza.app.finance.Fx.config
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {
    private val valid = config("4", "2027-01-01")
    private fun err(c: com.daraza.app.domain.model.InterestConfiguration) = InterestConfigurationValidator.validate(c).errorOrNull()

    // ---------------- interest configuration
    @Test fun `valid configurations pass`() {
        assertTrue(InterestConfigurationValidator.validate(valid) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validate(config("12", "2027-01-01", InterestRatePeriod.QUARTERLY, CompoundingFrequency.QUARTERLY)) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validate(config("3", "2027-01-01", InterestRatePeriod.CUSTOM, custom = 10)) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validate(config("0", "2027-01-01")) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validate(config("4", "2027-01-01", overdue = "6")) is DomainResult.Success)
    }

    @Test fun `negative rate is rejected`() = assertTrue(err(valid.copy(rate = BigDecimal("-1"))) is DomainError.InvalidInterestRate)

    @Test fun `too many decimal places are rejected`() {
        assertTrue(err(valid.copy(rate = BigDecimal("0.0000001"))) is DomainError.InvalidInterestRate)
        assertTrue(InterestConfigurationValidator.validate(valid.copy(rate = BigDecimal("0.000001"))) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validate(valid.copy(rate = BigDecimal("4.000000000"))) is DomainResult.Success) // trailing zeros are fine
    }

    @Test fun `absurd rates are rejected by annualised size`() {
        assertTrue(err(valid.copy(rate = BigDecimal("84"))) is DomainError.InvalidInterestRate)        // 84% a month = 1008% a year
        assertTrue(InterestConfigurationValidator.validate(valid.copy(rate = BigDecimal("83"))) is DomainResult.Success)
        assertTrue(err(config("3", "2027-01-01", InterestRatePeriod.DAILY)) is DomainError.InvalidInterestRate)       // 3% a day = 1,095% a year
        assertTrue(InterestConfigurationValidator.validate(config("2", "2027-01-01", InterestRatePeriod.DAILY)) is DomainResult.Success) // 730% a year
    }

    @Test fun `custom period needs days and only custom may have them`() {
        assertTrue(err(valid.copy(ratePeriod = InterestRatePeriod.CUSTOM, customPeriodDays = null)) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(ratePeriod = InterestRatePeriod.CUSTOM, customPeriodDays = 0)) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(ratePeriod = InterestRatePeriod.CUSTOM, customPeriodDays = 3651)) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(customPeriodDays = 10)) is DomainError.InvalidInterestConfiguration)
        assertTrue(InterestConfigurationValidator.validate(valid.copy(ratePeriod = InterestRatePeriod.CUSTOM, customPeriodDays = 3650)) is DomainResult.Success)
    }

    @Test fun `simple interest cannot compound and compound interest must`() {
        assertTrue(err(valid.copy(compoundingFrequency = CompoundingFrequency.MONTHLY)) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(calculationType = InterestCalculationType.COMPOUND, compoundingFrequency = CompoundingFrequency.NONE)) is DomainError.InvalidInterestConfiguration)
    }

    @Test fun `rate period and compounding frequency are independent`() {
        // every rate period with every compounding frequency is a valid combination
        for (period in InterestRatePeriod.entries) for (comp in CompoundingFrequency.entries) {
            val cfg = config("1", "2027-01-01", period, comp, custom = if (period == InterestRatePeriod.CUSTOM) 10 else null)
            assertTrue("$period / $comp", InterestConfigurationValidator.validate(cfg) is DomainResult.Success)
        }
    }

    @Test fun `overdue rate rules`() {
        assertTrue(err(valid.copy(overdueRateEnabled = true, overdueRate = null)) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(overdueRateEnabled = false, overdueRate = BigDecimal("6"))) is DomainError.InvalidInterestConfiguration)
        assertTrue(err(valid.copy(overdueRateEnabled = true, overdueRate = BigDecimal("-1"))) is DomainError.InvalidInterestRate)
        assertTrue(err(valid.copy(overdueRateEnabled = true, overdueRate = BigDecimal("90"))) is DomainError.InvalidInterestRate)
    }

    @Test fun `blank id is rejected`() = assertTrue(err(valid.copy(id = " ")) is DomainError.InvalidInterestConfiguration)

    @Test fun `a rate change must start later and keep the calculation structure`() {
        val next = config("6", "2027-01-01", id = "cfg-2", effective = "2027-03-01")
        assertTrue(InterestConfigurationValidator.validateRateChange(valid, next) is DomainResult.Success)
        assertTrue(InterestConfigurationValidator.validateRateChange(valid, next.copy(effectiveDate = d("2027-01-01"))).errorOrNull() is DomainError.InvalidInterestConfiguration)
        assertTrue(InterestConfigurationValidator.validateRateChange(valid, next.copy(effectiveDate = d("2026-12-01"))).errorOrNull() is DomainError.InvalidInterestConfiguration)
        assertTrue(InterestConfigurationValidator.validateRateChange(valid, next.copy(dayCountConvention = DayCountConvention.ACTUAL_365)).errorOrNull() is DomainError.InvalidInterestConfiguration)
        val compound = config("3", "2027-01-01", comp = CompoundingFrequency.MONTHLY, id = "cfg-3", effective = "2027-03-01")
        assertTrue(InterestConfigurationValidator.validateRateChange(valid, compound).errorOrNull() is DomainError.InvalidInterestConfiguration)
    }

    // ---------------- loans
    private fun newLoan(principal: Long = rs(10_000), type: LoanType = LoanType.OPEN_ENDED, maturity: String? = null, currency: String = "INR", status: LoanStatus = LoanStatus.ACTIVE) =
        NewLoan("b", Money(principal, currency), d("2027-01-01"), type, maturity?.let { d(it) }, "cfg-1", null, status)
    private fun loanErr(n: NewLoan) = LoanValidator.validateNewLoan(n, valid).errorOrNull()

    @Test fun `valid loans pass`() {
        assertTrue(LoanValidator.validateNewLoan(newLoan(), valid) is DomainResult.Success)
        assertTrue(LoanValidator.validateNewLoan(newLoan(type = LoanType.FIXED_TERM, maturity = "2027-04-01"), valid) is DomainResult.Success)
        assertTrue(LoanValidator.validateNewLoan(newLoan(status = LoanStatus.DRAFT), valid) is DomainResult.Success)
        assertTrue(LoanValidator.validateNewLoan(newLoan(principal = 1), valid) is DomainResult.Success)
        assertTrue(LoanValidator.validateNewLoan(newLoan(principal = LoanValidator.MAX_PRINCIPAL_PAISE), valid) is DomainResult.Success)
    }

    @Test fun `principal must be positive and within the limit`() {
        assertTrue(loanErr(newLoan(principal = 0)) is DomainError.InvalidLoanAmount)
        assertTrue(loanErr(newLoan(principal = -1)) is DomainError.InvalidLoanAmount)
        assertTrue(loanErr(newLoan(principal = LoanValidator.MAX_PRINCIPAL_PAISE + 1)) is DomainError.InvalidLoanAmount)
        assertTrue(loanErr(newLoan(principal = Long.MAX_VALUE)) is DomainError.InvalidLoanAmount)
    }

    @Test fun `only supported currencies`() = assertTrue(loanErr(newLoan(currency = "USD")) is DomainError.InvalidCurrency)

    @Test fun `fixed term needs a maturity date after the lending date`() {
        assertTrue(loanErr(newLoan(type = LoanType.FIXED_TERM, maturity = null)) is DomainError.InvalidMaturityDate)
        assertTrue(loanErr(newLoan(type = LoanType.FIXED_TERM, maturity = "2027-01-01")) is DomainError.InvalidMaturityDate)
        assertTrue(loanErr(newLoan(type = LoanType.FIXED_TERM, maturity = "2026-12-31")) is DomainError.InvalidMaturityDate)
    }

    @Test fun `open ended loans have no maturity date`() =
        assertTrue(loanErr(newLoan(type = LoanType.OPEN_ENDED, maturity = "2027-06-01")) is DomainError.InvalidMaturityDate)

    @Test fun `new loans can only be draft or active`() {
        assertTrue(loanErr(newLoan(status = LoanStatus.SETTLED)) is DomainError.LoanNotActive)
        assertTrue(loanErr(newLoan(status = LoanStatus.OVERDUE)) is DomainError.LoanNotActive)
    }

    @Test fun `initial configuration must start on the lending date`() {
        val wrong = valid.copy(effectiveDate = d("2027-02-01"))
        assertTrue(LoanValidator.validateNewLoan(newLoan(), wrong).errorOrNull() is DomainError.InvalidInterestConfiguration)
    }

    @Test fun `repayment amount validation`() {
        assertTrue(LoanValidator.validateRepaymentAmount(Money(1)) is DomainResult.Success)
        assertTrue(LoanValidator.validateRepaymentAmount(Money(0)).errorOrNull() is DomainError.InvalidRepaymentAmount)
        assertTrue(LoanValidator.validateRepaymentAmount(Money(-1)).errorOrNull() is DomainError.InvalidRepaymentAmount)
    }

    // ---------------- borrowers
    @Test fun `borrower name is required`() {
        assertTrue(BorrowerValidator.validate(NewBorrower("")).errorOrNull() is DomainError.InvalidBorrower)
        assertTrue(BorrowerValidator.validate(NewBorrower("   ")).errorOrNull() is DomainError.InvalidBorrower)
        assertTrue(BorrowerValidator.validate(NewBorrower("x".repeat(201))).errorOrNull() is DomainError.InvalidBorrower)
    }

    @Test fun `borrower fields are trimmed and blank optionals become null`() {
        val b = BorrowerValidator.validate(NewBorrower("  Rahul  ", " ", "", "  ", null)).getOrThrow()
        assertEquals("Rahul", b.name)
        assertNull(b.phoneNumber); assertNull(b.email); assertNull(b.address); assertNull(b.notes)
    }

    @Test fun `phone is optional but must look like a phone number when given`() {
        assertEquals("+91 98765 43210", BorrowerValidator.validate(NewBorrower("A", phoneNumber = " +91 98765 43210 ")).getOrNull()?.phoneNumber)
        assertTrue(BorrowerValidator.validate(NewBorrower("A", phoneNumber = "abc")).errorOrNull() is DomainError.InvalidBorrower)
    }

    @Test fun `email must look valid when given`() {
        assertTrue(BorrowerValidator.validate(NewBorrower("A", email = "a@b.co")) is DomainResult.Success)
        assertTrue(BorrowerValidator.validate(NewBorrower("A", email = "not-an-email")).errorOrNull() is DomainError.InvalidBorrower)
    }

    @Test fun `duplicate names are allowed because validation never checks uniqueness`() {
        assertTrue(BorrowerValidator.validate(NewBorrower("Rahul")) is DomainResult.Success)
        assertTrue(BorrowerValidator.validate(NewBorrower("Rahul")) is DomainResult.Success)
    }
}
