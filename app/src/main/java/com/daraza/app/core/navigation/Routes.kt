package com.daraza.app.core.navigation

/**
 * Routes of every screen beyond the four bottom-bar tabs. Ids are UUIDs, so they are safe inside a path.
 * Each path starts with a distinct literal so "create-loan" can never be mistaken for a loan id.
 */
object Routes {
    const val ARG_BORROWER_ID = "borrowerId"
    const val ARG_LOAN_ID = "loanId"
    const val ARG_SETTLE = "settle"
    const val ARG_REPLACE = "replace"

    const val ADD_BORROWER = "add-borrower"
    const val BORROWER = "borrower/{$ARG_BORROWER_ID}"
    const val BORROWER_EDIT = "borrower/{$ARG_BORROWER_ID}/edit"
    const val CREATE_LOAN = "create-loan?$ARG_BORROWER_ID={$ARG_BORROWER_ID}"
    const val PICK_LOAN = "pick-loan"
    const val LOAN = "loan/{$ARG_LOAN_ID}"
    const val LOAN_REPAY = "loan/{$ARG_LOAN_ID}/repay?$ARG_SETTLE={$ARG_SETTLE}&$ARG_REPLACE={$ARG_REPLACE}"
    const val LOAN_REPAYMENTS = "loan/{$ARG_LOAN_ID}/repayments"
    const val LOAN_LEDGER = "loan/{$ARG_LOAN_ID}/ledger"
    const val LOAN_EDIT = "loan/{$ARG_LOAN_ID}/edit"
    const val LOAN_RATE = "loan/{$ARG_LOAN_ID}/rate"

    // Stage 4: AI and voice settings.
    const val AI_GEMINI = "ai/gemini"
    const val AI_SARVAM = "ai/sarvam"
    const val AI_VOICE = "ai/voice"
    const val AI_PIN = "ai/pin"
    const val BACKUP = "settings/backup"
    const val IMPORT_EXPORT = "settings/import-export"
    const val NOTIFICATIONS = "settings/notifications"
    const val REMINDERS = "reminders"
    const val CALENDAR = "calendar"

    fun borrower(id: String) = "borrower/$id"
    fun borrowerEdit(id: String) = "borrower/$id/edit"
    fun createLoan(borrowerId: String? = null) = if (borrowerId == null) "create-loan" else "create-loan?$ARG_BORROWER_ID=$borrowerId"
    fun loan(id: String) = "loan/$id"
    fun repay(loanId: String, settle: Boolean = false, replaceRepaymentId: String? = null): String {
        val sb = StringBuilder("loan/$loanId/repay")
        val params = buildList {
            if (settle) add("$ARG_SETTLE=true")
            if (replaceRepaymentId != null) add("$ARG_REPLACE=$replaceRepaymentId")
        }
        if (params.isNotEmpty()) sb.append('?').append(params.joinToString("&"))
        return sb.toString()
    }
    fun repayments(loanId: String) = "loan/$loanId/repayments"
    fun ledger(loanId: String) = "loan/$loanId/ledger"
    fun editLoan(loanId: String) = "loan/$loanId/edit"
    fun changeRate(loanId: String) = "loan/$loanId/rate"

    /** Screens shown inside the tab bar are exactly the four top-level destinations; everything else hides it. */
    fun isTopLevel(route: String?): Boolean = DarazaDestination.fromRoute(route) != null
}
