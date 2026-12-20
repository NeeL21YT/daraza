package com.daraza.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Storage rules for every table below:
 *  - Money is INTEGER paise. Never formatted text, never REAL.
 *  - Dates are ISO-8601 TEXT (yyyy-MM-dd) with no time zone: a lending date is a calendar date, not an instant.
 *  - Timestamps are INTEGER epoch milliseconds (UTC).
 *  - Rates are TEXT holding a plain decimal string (BigDecimal.toPlainString) so they are exact.
 *  - Enums are TEXT holding the enum name.
 *  - Every foreign key is RESTRICT: history can never be orphaned or cascaded away.
 */

@Entity(
    tableName = "borrowers",
    indices = [Index("name"), Index("is_archived")],
)
data class BorrowerEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "phone_number") val phoneNumber: String?,
    val email: String?,
    val address: String?,
    val notes: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "is_archived") val isArchived: Boolean,
)

@Entity(tableName = "interest_configurations")
data class InterestConfigurationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "calculation_type") val calculationType: String,
    val rate: String,
    @ColumnInfo(name = "rate_period") val ratePeriod: String,
    @ColumnInfo(name = "custom_period_days") val customPeriodDays: Int?,
    @ColumnInfo(name = "day_count_convention") val dayCountConvention: String,
    @ColumnInfo(name = "compounding_frequency") val compoundingFrequency: String,
    @ColumnInfo(name = "repayment_allocation") val repaymentAllocation: String,
    @ColumnInfo(name = "overdue_rate_enabled") val overdueRateEnabled: Boolean,
    @ColumnInfo(name = "overdue_rate") val overdueRate: String?,
    @ColumnInfo(name = "effective_date") val effectiveDate: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "interest_basis", defaultValue = "REMAINING_PRINCIPAL") val interestBasis: String = "REMAINING_PRINCIPAL",
)

@Entity(
    tableName = "loans",
    foreignKeys = [
        ForeignKey(
            entity = BorrowerEntity::class,
            parentColumns = ["id"],
            childColumns = ["borrower_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = InterestConfigurationEntity::class,
            parentColumns = ["id"],
            childColumns = ["interest_configuration_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index("borrower_id"),
        Index("interest_configuration_id"),
        Index("status"),
        Index(value = ["borrower_id", "status"]),
    ],
)
data class LoanEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "borrower_id") val borrowerId: String,
    @ColumnInfo(name = "principal_paise") val principalPaise: Long,
    @ColumnInfo(name = "currency_code") val currencyCode: String,
    @ColumnInfo(name = "lending_date") val lendingDate: String,
    @ColumnInfo(name = "loan_type") val loanType: String,
    @ColumnInfo(name = "maturity_date") val maturityDate: String?,
    @ColumnInfo(name = "interest_configuration_id") val interestConfigurationId: String,
    val status: String,
    val notes: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val version: Long,
)

/** Which interest configurations belong to a loan (its rate history). Ordered by each configuration's effective date. */
@Entity(
    tableName = "loan_interest_configurations",
    primaryKeys = ["loan_id", "configuration_id"],
    foreignKeys = [
        ForeignKey(entity = LoanEntity::class, parentColumns = ["id"], childColumns = ["loan_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(
            entity = InterestConfigurationEntity::class,
            parentColumns = ["id"],
            childColumns = ["configuration_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("configuration_id")],
)
data class LoanInterestConfigurationEntity(
    @ColumnInfo(name = "loan_id") val loanId: String,
    @ColumnInfo(name = "configuration_id") val configurationId: String,
)

@Entity(
    tableName = "repayments",
    foreignKeys = [
        ForeignKey(entity = LoanEntity::class, parentColumns = ["id"], childColumns = ["loan_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("loan_id"), Index(value = ["loan_id", "repayment_date"])],
)
data class RepaymentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "loan_id") val loanId: String,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "repayment_date") val repaymentDate: String,
    @ColumnInfo(name = "allocation_to_interest_paise") val allocationToInterestPaise: Long,
    @ColumnInfo(name = "allocation_to_principal_paise") val allocationToPrincipalPaise: Long,
    @ColumnInfo(name = "payment_method") val paymentMethod: String,
    val reference: String?,
    val notes: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "reversed_at") val reversedAt: Long?,
)

/** Append-only audit ledger (UPDATE and DELETE are blocked by database triggers). */
@Entity(
    tableName = "financial_transactions",
    foreignKeys = [
        ForeignKey(entity = LoanEntity::class, parentColumns = ["id"], childColumns = ["loan_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(
            entity = FinancialTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["related_transaction_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index("loan_id"),
        Index(value = ["loan_id", "effective_date"]),
        Index("related_transaction_id"),
        Index(value = ["idempotency_key"], unique = true),
    ],
)
data class FinancialTransactionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "loan_id") val loanId: String,
    @ColumnInfo(name = "transaction_type") val transactionType: String,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "effective_date") val effectiveDate: String,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    val description: String,
    @ColumnInfo(name = "related_transaction_id") val relatedTransactionId: String?,
    /** Flat JSON object of strings (see MetadataCodec). */
    val metadata: String,
    /** Prevents the same logical entry being written twice (e.g. "repayment:<id>"). Unique when present. */
    @ColumnInfo(name = "idempotency_key") val idempotencyKey: String?,
)
