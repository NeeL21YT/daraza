package com.daraza.app.domain.model

import java.time.Instant

/**
 * A person the user lends to. Borrowers are never physically deleted: [isArchived] hides them
 * from active lists while preserving every loan, repayment and ledger entry that refers to them.
 * Duplicate names are allowed; identity is the stable [id] (a UUID string).
 */
data class Borrower(
    val id: String,
    val name: String,
    val phoneNumber: String? = null,
    val email: String? = null,
    val address: String? = null,
    val notes: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val isArchived: Boolean = false,
)

/** Input for creating a borrower (the repository assigns id and timestamps). */
data class NewBorrower(
    val name: String,
    val phoneNumber: String? = null,
    val email: String? = null,
    val address: String? = null,
    val notes: String? = null,
    /**
     * Optional client-generated id that makes creation idempotent (used by AI-assisted flows): creating twice with the same
     * id returns the borrower already stored instead of a duplicate. Null = the repository assigns a fresh id.
     */
    val id: String? = null,
)
