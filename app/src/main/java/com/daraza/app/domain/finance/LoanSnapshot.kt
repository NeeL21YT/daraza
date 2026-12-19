package com.daraza.app.domain.finance

import com.daraza.app.domain.model.InterestAdjustment
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.Repayment
import java.time.Instant
import java.time.LocalDate

/**
 * Everything needed to value a loan, as plain data: the loan, its interest configurations (rate history),
 * and its repayments and interest adjustments (including reversed ones, kept for audit).
 */
data class LoanSnapshot(
    val loan: Loan,
    val configurations: List<InterestConfiguration>,
    val repayments: List<Repayment>,
    val adjustments: List<InterestAdjustment> = emptyList(),
) {
    /**
     * Active events in chronological order: by effective date, then by when they were recorded, then
     * adjustments before repayments, then id (so the order is total and deterministic).
     *
     * @param asKnownAt when set, reconstructs the picture as it was known at that instant: entries recorded
     *   later are ignored and entries reversed later are still counted.
     */
    fun events(asKnownAt: Instant? = null): List<LoanEvent> {
        data class Keyed(val date: LocalDate, val recordedAt: Instant, val kind: Int, val event: LoanEvent)

        fun active(recordedAt: Instant, reversedAt: Instant?): Boolean =
            if (asKnownAt == null) {
                reversedAt == null
            } else {
                !recordedAt.isAfter(asKnownAt) && (reversedAt == null || reversedAt.isAfter(asKnownAt))
            }

        val keyed = ArrayList<Keyed>()
        for (a in adjustments) {
            if (active(a.recordedAt, a.reversedAt)) {
                keyed += Keyed(a.effectiveDate, a.recordedAt, 0, AdjustmentEvent(a.transactionId, a.effectiveDate, a.amount.amountInPaise))
            }
        }
        for (r in repayments) {
            if (active(r.createdAt, r.reversedAt)) {
                keyed += Keyed(
                    r.repaymentDate, r.createdAt, 1,
                    RepaymentEvent(r.id, r.repaymentDate, r.allocationToInterest.amountInPaise, r.allocationToPrincipal.amountInPaise),
                )
            }
        }
        return keyed
            .sortedWith(compareBy<Keyed>({ it.date }, { it.recordedAt }, { it.kind }, { it.event.id }))
            .map { it.event }
    }

    /** Configurations known at [asKnownAt] (the first, which starts on the lending date, is always known). */
    fun configurations(asKnownAt: Instant? = null): List<InterestConfiguration> =
        configurations
            .filter { asKnownAt == null || it.effectiveDate == loan.lendingDate || !it.createdAt.isAfter(asKnownAt) }
            .sortedBy { it.effectiveDate }
}
