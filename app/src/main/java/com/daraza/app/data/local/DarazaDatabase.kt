package com.daraza.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Single on-device SQLite database.
 *
 * Version history (see DarazaMigrations and app/schemas/):
 *  1. Stage 1: app_meta only.
 *  2. Stage 2: borrowers, interest_configurations, loans, loan_interest_configurations, repayments,
 *     financial_transactions. All money is INTEGER paise.
 *  3. Stage 4: conversations and conversation_messages (assistant chat history; no financial data is duplicated).
 *  4. Interest basis on interest_configurations (`REMAINING_PRINCIPAL` default vs `FULL_PRINCIPAL`).
 */
@Database(
    entities = [
        AppMetaEntity::class,
        BorrowerEntity::class,
        InterestConfigurationEntity::class,
        LoanEntity::class,
        LoanInterestConfigurationEntity::class,
        RepaymentEntity::class,
        FinancialTransactionEntity::class,
        ConversationEntity::class,
        ConversationMessageEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class DarazaDatabase : RoomDatabase() {
    abstract fun appMetaDao(): AppMetaDao
    abstract fun borrowerDao(): BorrowerDao
    abstract fun interestConfigurationDao(): InterestConfigurationDao
    abstract fun loanDao(): LoanDao
    abstract fun loanInterestConfigurationDao(): LoanInterestConfigurationDao
    abstract fun repaymentDao(): RepaymentDao
    abstract fun financialTransactionDao(): FinancialTransactionDao
    abstract fun conversationDao(): ConversationDao

    companion object {
        const val NAME = "daraza.db"

        fun create(context: Context): DarazaDatabase =
            configure(Room.databaseBuilder(context.applicationContext, DarazaDatabase::class.java, NAME)).build()

        /**
         * The one place that applies Daraza's mandatory database configuration: explicit migrations only
         * (never destructive) plus the audit triggers on fresh databases. Tests must use this too.
         */
        fun configure(builder: Builder<DarazaDatabase>): Builder<DarazaDatabase> =
            builder
                .addMigrations(*DarazaMigrations.ALL)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        DarazaTriggers.ALL.forEach(db::execSQL)
                    }
                })
    }
}
