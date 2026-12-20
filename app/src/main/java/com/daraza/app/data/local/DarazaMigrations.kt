package com.daraza.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Explicit, ordered schema migrations.
 *
 * Daraza stores people's money records, so it NEVER uses `fallbackToDestructiveMigration()`.
 * Every schema change must:
 *  1. bump `DarazaDatabase.version`,
 *  2. add a [Migration] here that preserves all existing rows,
 *  3. commit the regenerated JSON in `app/schemas/`, and
 *  4. add a migration test (androidTest, MigrationTestHelper) that seeds the previous version first.
 */
object DarazaMigrations {

    /**
     * 1 -> 2 (Stage 2): adds the lending tables. `app_meta` is untouched, so all Stage 1 data is preserved.
     * The CREATE statements are copied verbatim from the exported schema (app/schemas/.../2.json) so that a
     * migrated database is identical to a freshly created one. Audit triggers are added at the end.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_1_2_STATEMENTS.forEach(db::execSQL)
            DarazaTriggers.ALL.forEach(db::execSQL)
        }
    }

    /**
     * 2 -> 3 (Stage 4): adds the assistant's conversation history. Purely additive: no existing table is touched, so every
     * borrower, loan, repayment and ledger entry is preserved. Statements are copied from the exported schema (3.json).
     */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_2_3_STATEMENTS.forEach(db::execSQL)
        }
    }

    /**
     * 3 -> 4: adds `interest_basis` (`REMAINING_PRINCIPAL` default vs `FULL_PRINCIPAL`) to `interest_configurations`.
     * Existing rows default to `REMAINING_PRINCIPAL` without modifying any stored balances or history.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `interest_configurations` ADD COLUMN `interest_basis` TEXT NOT NULL DEFAULT 'REMAINING_PRINCIPAL'")
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

    private val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `conversations` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `conversation_messages` (`id` TEXT NOT NULL, `conversation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `text` TEXT NOT NULL, `payload` TEXT, `status` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`conversation_id`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_conversation_messages_conversation_id_created_at` ON `conversation_messages` (`conversation_id`, `created_at`)",
    )

    private val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `borrowers` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `phone_number` TEXT, `email` TEXT, `address` TEXT, `notes` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `is_archived` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE INDEX IF NOT EXISTS `index_borrowers_name` ON `borrowers` (`name`)",
        "CREATE INDEX IF NOT EXISTS `index_borrowers_is_archived` ON `borrowers` (`is_archived`)",
        "CREATE TABLE IF NOT EXISTS `interest_configurations` (`id` TEXT NOT NULL, `calculation_type` TEXT NOT NULL, `rate` TEXT NOT NULL, `rate_period` TEXT NOT NULL, `custom_period_days` INTEGER, `day_count_convention` TEXT NOT NULL, `compounding_frequency` TEXT NOT NULL, `repayment_allocation` TEXT NOT NULL, `overdue_rate_enabled` INTEGER NOT NULL, `overdue_rate` TEXT, `effective_date` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `loans` (`id` TEXT NOT NULL, `borrower_id` TEXT NOT NULL, `principal_paise` INTEGER NOT NULL, `currency_code` TEXT NOT NULL, `lending_date` TEXT NOT NULL, `loan_type` TEXT NOT NULL, `maturity_date` TEXT, `interest_configuration_id` TEXT NOT NULL, `status` TEXT NOT NULL, `notes` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `version` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`borrower_id`) REFERENCES `borrowers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`interest_configuration_id`) REFERENCES `interest_configurations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        "CREATE INDEX IF NOT EXISTS `index_loans_borrower_id` ON `loans` (`borrower_id`)",
        "CREATE INDEX IF NOT EXISTS `index_loans_interest_configuration_id` ON `loans` (`interest_configuration_id`)",
        "CREATE INDEX IF NOT EXISTS `index_loans_status` ON `loans` (`status`)",
        "CREATE INDEX IF NOT EXISTS `index_loans_borrower_id_status` ON `loans` (`borrower_id`, `status`)",
        "CREATE TABLE IF NOT EXISTS `loan_interest_configurations` (`loan_id` TEXT NOT NULL, `configuration_id` TEXT NOT NULL, PRIMARY KEY(`loan_id`, `configuration_id`), FOREIGN KEY(`loan_id`) REFERENCES `loans`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`configuration_id`) REFERENCES `interest_configurations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        "CREATE INDEX IF NOT EXISTS `index_loan_interest_configurations_configuration_id` ON `loan_interest_configurations` (`configuration_id`)",
        "CREATE TABLE IF NOT EXISTS `repayments` (`id` TEXT NOT NULL, `loan_id` TEXT NOT NULL, `amount_paise` INTEGER NOT NULL, `repayment_date` TEXT NOT NULL, `allocation_to_interest_paise` INTEGER NOT NULL, `allocation_to_principal_paise` INTEGER NOT NULL, `payment_method` TEXT NOT NULL, `reference` TEXT, `notes` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `reversed_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`loan_id`) REFERENCES `loans`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        "CREATE INDEX IF NOT EXISTS `index_repayments_loan_id` ON `repayments` (`loan_id`)",
        "CREATE INDEX IF NOT EXISTS `index_repayments_loan_id_repayment_date` ON `repayments` (`loan_id`, `repayment_date`)",
        "CREATE TABLE IF NOT EXISTS `financial_transactions` (`id` TEXT NOT NULL, `loan_id` TEXT NOT NULL, `transaction_type` TEXT NOT NULL, `amount_paise` INTEGER NOT NULL, `effective_date` TEXT NOT NULL, `recorded_at` INTEGER NOT NULL, `description` TEXT NOT NULL, `related_transaction_id` TEXT, `metadata` TEXT NOT NULL, `idempotency_key` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`loan_id`) REFERENCES `loans`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`related_transaction_id`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        "CREATE INDEX IF NOT EXISTS `index_financial_transactions_loan_id` ON `financial_transactions` (`loan_id`)",
        "CREATE INDEX IF NOT EXISTS `index_financial_transactions_loan_id_effective_date` ON `financial_transactions` (`loan_id`, `effective_date`)",
        "CREATE INDEX IF NOT EXISTS `index_financial_transactions_related_transaction_id` ON `financial_transactions` (`related_transaction_id`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_transactions_idempotency_key` ON `financial_transactions` (`idempotency_key`)",
    )
}
