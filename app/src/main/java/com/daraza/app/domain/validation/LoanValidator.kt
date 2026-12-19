package com.daraza.app.domain.validation

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewLoan

object LoanValidator {
    /** ₹10 trillion in paise: far beyond any real loan, small enough that interest arithmetic cannot overflow a Long. */
    const val MAX_PRINCIPAL_PAISE = 1_000_000_000_000_000L

    val SUPPORTED_CURRENCIES = setOf("INR")

    fun validateNewLoan(loan: NewLoan, initialConfiguration: InterestConfiguration): DomainResult<NewLoan> {
        val principal = loan.principal
        if (principal.currencyCode !in SUPPORTED_CURRENCIES) return DomainError.InvalidCurrency(principal.currencyCode).asFailure()
        if (principal.amountInPaise <= 0 || principal.amountInPaise > MAX_PRINCIPAL_PAISE) {
            return DomainError.InvalidLoanAmount(principal.amountInPaise).asFailure()
        }
        when (loan.loanType) {
            LoanType.FIXED_TERM -> {
                val maturity = loan.maturityDate
                    ?: return DomainError.InvalidMaturityDate("a fixed-term loan needs a maturity date").asFailure()
                if (!maturity.isAfter(loan.lendingDate)) {
                    return DomainError.InvalidMaturityDate("the maturity date must be after the lending date").asFailure()
                }
            }
            LoanType.OPEN_ENDED -> if (loan.maturityDate != null) {
                return DomainError.InvalidMaturityDate("an open-ended loan has no maturity date").asFailure()
            }
        }
        if (loan.status != LoanStatus.ACTIVE && loan.status != LoanStatus.DRAFT) {
            return DomainError.LoanNotActive("new", loan.status.name).asFailure()
        }
        if (initialConfiguration.effectiveDate != loan.lendingDate) {
            return DomainError.InvalidInterestConfiguration(
                "the initial interest configuration must take effect on the lending date (${loan.lendingDate})",
            ).asFailure()
        }
        return loan.asSuccess()
    }

    fun validateRepaymentAmount(amount: Money): DomainResult<Money> =
        if (amount.amountInPaise <= 0) DomainError.InvalidRepaymentAmount(amount.amountInPaise).asFailure() else amount.asSuccess()
}
