package com.daraza.app.data.local

import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.TransactionType
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/*
 * Entity <-> domain mapping. Unreadable stored values (unknown enum text, malformed date) throw
 * IllegalArgumentException, which the repository layer reports as DomainError.StorageFailure.
 */

private fun Long.toInstant(): Instant = Instant.ofEpochMilli(this)

fun BorrowerEntity.toDomain() = Borrower(id, name, phoneNumber, email, address, notes, createdAt.toInstant(), updatedAt.toInstant(), isArchived)

fun Borrower.toEntity() = BorrowerEntity(id, name, phoneNumber, email, address, notes, createdAt.toEpochMilli(), updatedAt.toEpochMilli(), isArchived)

fun InterestConfigurationEntity.toDomain() = InterestConfiguration(
    id = id,
    calculationType = InterestCalculationType.valueOf(calculationType),
    rate = BigDecimal(rate),
    ratePeriod = InterestRatePeriod.valueOf(ratePeriod),
    customPeriodDays = customPeriodDays,
    dayCountConvention = DayCountConvention.valueOf(dayCountConvention),
    compoundingFrequency = CompoundingFrequency.valueOf(compoundingFrequency),
    repaymentAllocation = RepaymentAllocation.valueOf(repaymentAllocation),
    overdueRateEnabled = overdueRateEnabled,
    overdueRate = overdueRate?.let { BigDecimal(it) },
    effectiveDate = LocalDate.parse(effectiveDate),
    createdAt = createdAt.toInstant(),
    principalBasis = InterestPrincipalBasis.valueOf(interestBasis),
)

fun InterestConfiguration.toEntity() = InterestConfigurationEntity(
    id = id,
    calculationType = calculationType.name,
    rate = rate.toPlainString(),
    ratePeriod = ratePeriod.name,
    customPeriodDays = customPeriodDays,
    dayCountConvention = dayCountConvention.name,
    compoundingFrequency = compoundingFrequency.name,
    repaymentAllocation = repaymentAllocation.name,
    overdueRateEnabled = overdueRateEnabled,
    overdueRate = overdueRate?.toPlainString(),
    effectiveDate = effectiveDate.toString(),
    createdAt = createdAt.toEpochMilli(),
    interestBasis = principalBasis.name,
)

fun LoanEntity.toDomain() = Loan(
    id = id,
    borrowerId = borrowerId,
    principal = Money(principalPaise, currencyCode),
    lendingDate = LocalDate.parse(lendingDate),
    loanType = LoanType.valueOf(loanType),
    maturityDate = maturityDate?.let { LocalDate.parse(it) },
    interestConfigurationId = interestConfigurationId,
    status = LoanStatus.valueOf(status),
    notes = notes,
    createdAt = createdAt.toInstant(),
    updatedAt = updatedAt.toInstant(),
    version = version,
)

fun Loan.toEntity() = LoanEntity(
    id = id,
    borrowerId = borrowerId,
    principalPaise = principal.amountInPaise,
    currencyCode = principal.currencyCode,
    lendingDate = lendingDate.toString(),
    loanType = loanType.name,
    maturityDate = maturityDate?.toString(),
    interestConfigurationId = interestConfigurationId,
    status = status.name,
    notes = notes,
    createdAt = createdAt.toEpochMilli(),
    updatedAt = updatedAt.toEpochMilli(),
    version = version,
)

fun RepaymentEntity.toDomain(currencyCode: String) = Repayment(
    id = id,
    loanId = loanId,
    amount = Money(amountPaise, currencyCode),
    repaymentDate = LocalDate.parse(repaymentDate),
    allocationToInterest = Money(allocationToInterestPaise, currencyCode),
    allocationToPrincipal = Money(allocationToPrincipalPaise, currencyCode),
    paymentMethod = PaymentMethod.valueOf(paymentMethod),
    reference = reference,
    notes = notes,
    createdAt = createdAt.toInstant(),
    updatedAt = updatedAt.toInstant(),
    reversedAt = reversedAt?.toInstant(),
)

fun Repayment.toEntity() = RepaymentEntity(
    id = id,
    loanId = loanId,
    amountPaise = amount.amountInPaise,
    repaymentDate = repaymentDate.toString(),
    allocationToInterestPaise = allocationToInterest.amountInPaise,
    allocationToPrincipalPaise = allocationToPrincipal.amountInPaise,
    paymentMethod = paymentMethod.name,
    reference = reference,
    notes = notes,
    createdAt = createdAt.toEpochMilli(),
    updatedAt = updatedAt.toEpochMilli(),
    reversedAt = reversedAt?.toEpochMilli(),
)

fun FinancialTransactionEntity.toDomain(currencyCode: String) = FinancialTransaction(
    id = id,
    loanId = loanId,
    type = TransactionType.valueOf(transactionType),
    amount = Money(amountPaise, currencyCode),
    effectiveDate = LocalDate.parse(effectiveDate),
    recordedAt = recordedAt.toInstant(),
    description = description,
    relatedTransactionId = relatedTransactionId,
    metadata = MetadataCodec.decode(metadata),
)
