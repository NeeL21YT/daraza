package com.daraza.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BorrowerDao {
    @Insert
    suspend fun insert(entity: BorrowerEntity)

    @Update
    suspend fun update(entity: BorrowerEntity): Int

    @Query("SELECT * FROM borrowers WHERE id = :id")
    suspend fun get(id: String): BorrowerEntity?

    @Query("SELECT name FROM borrowers WHERE is_archived = 0 ORDER BY name COLLATE NOCASE, created_at, id")
    suspend fun listActiveNames(): List<String>

    @Query("SELECT * FROM borrowers WHERE is_archived = 0 ORDER BY name COLLATE NOCASE, created_at, id")
    fun observeActive(): Flow<List<BorrowerEntity>>

    @Query("SELECT * FROM borrowers ORDER BY name COLLATE NOCASE, created_at, id")
    fun observeAll(): Flow<List<BorrowerEntity>>
}

@Dao
interface InterestConfigurationDao {
    @Insert
    suspend fun insert(entity: InterestConfigurationEntity)

    @Update
    suspend fun update(entity: InterestConfigurationEntity): Int

    @Query("SELECT * FROM interest_configurations WHERE id = :id")
    suspend fun get(id: String): InterestConfigurationEntity?

    @Query("SELECT COUNT(*) FROM loan_interest_configurations WHERE configuration_id = :id")
    suspend fun usageCount(id: String): Int
}

@Dao
interface LoanDao {
    @Insert
    suspend fun insert(entity: LoanEntity)

    @Update
    suspend fun update(entity: LoanEntity): Int

    @Query("SELECT * FROM loans WHERE id = :id")
    suspend fun get(id: String): LoanEntity?

    @Query("SELECT * FROM loans ORDER BY lending_date DESC, created_at DESC, id")
    fun observeAll(): Flow<List<LoanEntity>>

    @Query("SELECT * FROM loans WHERE borrower_id = :borrowerId ORDER BY lending_date DESC, created_at DESC, id")
    fun observeForBorrower(borrowerId: String): Flow<List<LoanEntity>>

    @Query("SELECT COUNT(*) FROM loans WHERE borrower_id = :borrowerId")
    suspend fun countForBorrower(borrowerId: String): Int
}

/** A configuration together with the loan it belongs to (for observing every loan's rate history at once). */
data class LoanConfigurationRow(
    @ColumnInfo(name = "loan_id") val loanId: String,
    @Embedded val configuration: InterestConfigurationEntity,
)

@Dao
interface LoanInterestConfigurationDao {
    @Insert
    suspend fun insert(entity: LoanInterestConfigurationEntity)

    @Query(
        """
        SELECT l.loan_id AS loan_id, c.* FROM interest_configurations c
        INNER JOIN loan_interest_configurations l ON l.configuration_id = c.id
        ORDER BY c.effective_date, c.created_at, c.id
        """,
    )
    fun observeAll(): Flow<List<LoanConfigurationRow>>

    @Query(
        """
        SELECT c.* FROM interest_configurations c
        INNER JOIN loan_interest_configurations l ON l.configuration_id = c.id
        WHERE l.loan_id = :loanId
        ORDER BY c.effective_date, c.created_at, c.id
        """,
    )
    suspend fun configurationsForLoan(loanId: String): List<InterestConfigurationEntity>
}

@Dao
interface RepaymentDao {
    @Insert
    suspend fun insert(entity: RepaymentEntity)

    @Query("SELECT * FROM repayments WHERE id = :id")
    suspend fun get(id: String): RepaymentEntity?

    @Query("SELECT * FROM repayments WHERE loan_id = :loanId ORDER BY repayment_date, created_at, rowid")
    suspend fun forLoan(loanId: String): List<RepaymentEntity>

    @Query("SELECT * FROM repayments ORDER BY repayment_date, created_at, rowid")
    fun observeAll(): Flow<List<RepaymentEntity>>

    @Query("SELECT * FROM repayments WHERE loan_id = :loanId ORDER BY repayment_date, created_at, rowid")
    fun observeForLoan(loanId: String): Flow<List<RepaymentEntity>>

    /** Marks a repayment reversed exactly once. Returns the number of rows changed (0 if already reversed). */
    @Query("UPDATE repayments SET reversed_at = :at, updated_at = :at WHERE id = :id AND reversed_at IS NULL")
    suspend fun markReversed(id: String, at: Long): Int
}

@Dao
interface FinancialTransactionDao {
    /** Plain insert: a duplicate id or idempotency key raises a constraint error (mapped to DuplicateTransaction). There is deliberately no update or delete. */
    @Insert
    suspend fun insert(entity: FinancialTransactionEntity)

    @Query("SELECT * FROM financial_transactions WHERE id = :id")
    suspend fun get(id: String): FinancialTransactionEntity?

    @Query("SELECT * FROM financial_transactions WHERE idempotency_key = :key")
    suspend fun findByKey(key: String): FinancialTransactionEntity?

    @Query("SELECT * FROM financial_transactions WHERE loan_id = :loanId ORDER BY effective_date, recorded_at, rowid")
    suspend fun forLoan(loanId: String): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE loan_id = :loanId ORDER BY effective_date, recorded_at, rowid")
    fun observeForLoan(loanId: String): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM financial_transactions ORDER BY effective_date, recorded_at, rowid")
    fun observeAll(): Flow<List<FinancialTransactionEntity>>

    /** Newest first, hiding the per-repayment interest bookkeeping lines (accrued/capitalised) that would drown out real events. */
    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE transaction_type NOT IN ('INTEREST_ACCRUED', 'INTEREST_CAPITALIZED')
        ORDER BY recorded_at DESC, rowid DESC LIMIT :limit
        """,
    )
    fun observeRecent(limit: Int): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT MAX(recorded_at) FROM financial_transactions WHERE loan_id = :loanId")
    suspend fun maxRecordedAt(loanId: String): Long?
}
