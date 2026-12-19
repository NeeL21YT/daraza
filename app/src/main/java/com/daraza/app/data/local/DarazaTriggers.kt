package com.daraza.app.data.local

/**
 * Database-level audit protection. Room does not model triggers, so they are created in
 * `DarazaDatabase`'s onCreate callback (fresh installs) and in the 1→2 migration (upgrades).
 * Statements use IF NOT EXISTS, so applying them twice is harmless.
 *
 *  - financial_transactions is append-only: no UPDATE, no DELETE.
 *  - repayments can never be deleted, and the recorded amount/allocation/date can never change.
 *    The only permitted change is setting reversed_at once (and updated_at with it).
 */
object DarazaTriggers {
    val ALL: List<String> = listOf(
        """
        CREATE TRIGGER IF NOT EXISTS trg_financial_transactions_no_update
        BEFORE UPDATE ON financial_transactions
        BEGIN SELECT RAISE(ABORT, 'financial_transactions is append-only: UPDATE is not allowed'); END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS trg_financial_transactions_no_delete
        BEFORE DELETE ON financial_transactions
        BEGIN SELECT RAISE(ABORT, 'financial_transactions is append-only: DELETE is not allowed'); END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS trg_repayments_no_delete
        BEFORE DELETE ON repayments
        BEGIN SELECT RAISE(ABORT, 'repayments cannot be deleted: reverse them instead'); END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS trg_repayments_immutable
        BEFORE UPDATE OF id, loan_id, amount_paise, repayment_date, allocation_to_interest_paise,
            allocation_to_principal_paise, payment_method, reference, notes, created_at ON repayments
        BEGIN SELECT RAISE(ABORT, 'a recorded repayment cannot be edited: reverse it and record a replacement'); END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS trg_repayments_reverse_once
        BEFORE UPDATE OF reversed_at ON repayments
        WHEN OLD.reversed_at IS NOT NULL
        BEGIN SELECT RAISE(ABORT, 'this repayment has already been reversed'); END
        """.trimIndent(),
    )
}
