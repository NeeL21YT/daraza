package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainException
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.domainCatching
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.EffectiveRate
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.LoanType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.TreeSet

/** A dated change to a loan's balances, already reduced to integer paise. Supplied in chronological order. */
sealed interface LoanEvent {
    val id: String
    val date: LocalDate
}

/** A repayment with its PERMANENT allocation (taken from the stored record, never recomputed). */
data class RepaymentEvent(
    override val id: String,
    override val date: LocalDate,
    val interestPaid: Long,
    val principalPaid: Long,
) : LoanEvent

/** A manual interest change: positive adds interest owed, negative waives it. */
data class AdjustmentEvent(
    override val id: String,
    override val date: LocalDate,
    val amount: Long,
) : LoanEvent

data class AccrualInput(
    val lendingDate: LocalDate,
    val principalInPaise: Long,
    val loanType: LoanType,
    val maturityDate: LocalDate?,
    /** Ascending by effectiveDate; the first must take effect on [lendingDate]. */
    val configurations: List<InterestConfiguration>,
    val events: List<LoanEvent>,
    val asOfDate: LocalDate,
)

/** State immediately after one event was applied. All values are whole paise. */
data class EventResult(
    val eventId: String,
    val date: LocalDate,
    /** Interest owed just before the event (after rounding at this boundary). */
    val interestDueBefore: Long,
    /** Interest that accrued since the previous event (excludes manual adjustments). */
    val interestGenerated: Long,
    /** The part of [interestGenerated] that was capitalised. */
    val capitalizedGenerated: Long,
    val principalBefore: Long,
    val principalAfter: Long,
    val interestAfter: Long,
)

data class AccrualResult(
    val asOfDate: LocalDate,
    val outstandingPrincipal: Long,
    val capitalizedInterest: Long,
    val accruedInterest: Long,
    val interestPaid: Long,
    val principalPaid: Long,
    /** Net of manual adjustments (+ added, − waived). */
    val interestAdjusted: Long,
    val effectiveRate: EffectiveRate,
    val nextCompoundingDate: LocalDate?,
    val eventResults: List<EventResult>,
)

/**
 * Deterministic, offline interest engine. Replays a loan's life from its lending date to any as-of date.
 * It never reads a clock: the as-of date is always an explicit input.
 *
 * ## Method
 * Time is cut into segments at every breakpoint: lending date, as-of date, repayments/adjustments,
 * rate-configuration changes, maturity date and compounding boundaries. In each segment the configuration in
 * force at the segment start is used (the overdue rate replaces the standard rate from the maturity date on, when enabled).
 *
 * ## Order of operations on a date D
 *  1. Interest accrues up to D (end-exclusive day count: interest through D is counted on D).
 *  2. If D is a compounding boundary, accrued interest is capitalised.
 *  3. Events dated D are applied in the given order (a repayment on a compounding date therefore pays capitalised interest).
 *
 * ## Rounding boundaries (HALF_UP to whole paise; nowhere else)
 *  - When an event is applied: capitalised and accrued interest are each rounded, because the event's allocation is permanent integer paise.
 *  - At the reporting date (when the result is built): each component is rounded.
 *  Everything between boundaries is carried unrounded at 34 significant digits.
 *
 * ## Interest payment order
 * A repayment's interest part settles capitalised (older) interest first, then accrued interest.
 */
object InterestAccrualEngine {
    /** Longest supported span, in days (~100 years): keeps day-by-day compounding bounded. */
    const val MAX_HORIZON_DAYS = 36_600L

    fun accrue(input: AccrualInput): DomainResult<AccrualResult> = domainCatching { run(input) }

    private fun run(input: AccrualInput): AccrualResult {
        val lending = input.lendingDate
        val asOf = input.asOfDate
        if (asOf.isBefore(lending)) throw DomainException(DomainError.DateBeforeLendingDate(asOf, lending))
        if (ChronoUnit.DAYS.between(lending, asOf) > MAX_HORIZON_DAYS) {
            throw DomainException(DomainError.DateOutOfRange("calculation date is more than 100 years after the lending date"))
        }
        val configs = input.configurations
        if (configs.isEmpty() || configs.first().effectiveDate != lending) {
            throw DomainException(DomainError.InvalidInterestConfiguration("the first interest configuration must take effect on the lending date"))
        }
        for (i in 1 until configs.size) {
            if (!configs[i].effectiveDate.isAfter(configs[i - 1].effectiveDate)) {
                throw DomainException(DomainError.InvalidInterestConfiguration("interest configurations must have strictly increasing effective dates"))
            }
        }
        val first = configs.first()
        val compounding = first.calculationType == InterestCalculationType.COMPOUND
        if (configs.any { it.calculationType != first.calculationType || it.compoundingFrequency != first.compoundingFrequency }) {
            throw DomainException(DomainError.InvalidInterestConfiguration("calculation type and compounding frequency cannot change during a loan"))
        }

        // ---- validate events
        val seen = HashSet<String>()
        var previousDate = lending
        for (event in input.events) {
            if (!seen.add(event.id)) throw DomainException(DomainError.DuplicateTransaction(event.id))
            if (event.date.isBefore(lending)) throw DomainException(DomainError.DateBeforeLendingDate(event.date, lending))
            if (event.date.isBefore(previousDate)) throw DomainException(DomainError.InconsistentHistory("events are not in chronological order"))
            previousDate = event.date
        }
        val events = input.events.filter { !it.date.isAfter(asOf) }

        // ---- breakpoints
        val fixedMaturity = if (input.loanType == LoanType.FIXED_TERM) input.maturityDate else null
        val boundaries = if (compounding) CompoundingSchedule.boundariesUpTo(lending, first.compoundingFrequency, asOf) else emptyList()
        val boundaryIndex = HashMap<LocalDate, Int>(boundaries.size * 2)
        boundaries.forEachIndexed { index, date -> boundaryIndex[date] = index }

        val breakpoints = TreeSet<LocalDate>()
        breakpoints += lending
        breakpoints += asOf
        configs.forEach { if (it.effectiveDate.isAfter(lending) && !it.effectiveDate.isAfter(asOf)) breakpoints += it.effectiveDate }
        if (fixedMaturity != null && fixedMaturity.isAfter(lending) && !fixedMaturity.isAfter(asOf)) breakpoints += fixedMaturity
        breakpoints.addAll(boundaries)
        events.forEach { breakpoints += it.date }

        // ---- replay
        var principal = input.principalInPaise
        var capitalized = BigDecimal.ZERO
        var accrued = BigDecimal.ZERO
        var cursor = lending
        var eventIndex = 0
        var lastCapAfter = 0L
        var lastInterestAfter = 0L
        var interestPaid = 0L
        var principalPaid = 0L
        var interestAdjusted = 0L
        val results = ArrayList<EventResult>()

        for (b in breakpoints) {
            if (b.isAfter(cursor)) {
                val cfg = configAt(configs, cursor)
                val overdue = isOverdueRate(cfg, fixedMaturity, cursor)
                val ratePercent = if (overdue) cfg.overdueRate!! else cfg.rate
                val basePrincipal = if (cfg.principalBasis == InterestPrincipalBasis.FULL_PRINCIPAL && principal > 0L) {
                    input.principalInPaise
                } else {
                    principal
                }
                val index = boundaryIndex[b]
                val full = index != null && (if (index == 0) lending else boundaries[index - 1]) == cursor
                val segment = InterestCalculator.forType(cfg.calculationType).accrue(
                    SegmentInput(
                        start = cursor,
                        end = b,
                        principal = BigDecimal.valueOf(basePrincipal),
                        capitalized = capitalized,
                        configuration = cfg,
                        ratePercent = ratePercent,
                        isFullCompoundingPeriod = full,
                    ),
                )
                accrued = accrued.add(segment.accrued, InterestRateConverter.MC)
                capitalized = capitalized.add(segment.capitalized, InterestRateConverter.MC)
                if (index != null) { // capitalisation boundary
                    capitalized = capitalized.add(accrued, InterestRateConverter.MC)
                    accrued = BigDecimal.ZERO
                }
                cursor = b
            }

            while (eventIndex < events.size && events[eventIndex].date == b) {
                val event = events[eventIndex++]
                var cap = roundToPaise(capitalized)
                var acc = roundToPaise(accrued)
                val interestDue = Math.addExact(cap, acc)
                val generated = interestDue - lastInterestAfter
                val capGenerated = cap - lastCapAfter
                val principalBefore = principal
                when (event) {
                    is RepaymentEvent -> {
                        if (event.interestPaid < 0 || event.principalPaid < 0) {
                            throw DomainException(DomainError.InconsistentHistory("repayment ${event.id} has a negative allocation"))
                        }
                        if (event.interestPaid > interestDue) {
                            throw DomainException(DomainError.InconsistentHistory("repayment ${event.id} pays more interest than is owed on ${event.date}"))
                        }
                        if (event.principalPaid > principal) {
                            throw DomainException(DomainError.InconsistentHistory("repayment ${event.id} pays more principal than is outstanding on ${event.date}"))
                        }
                        val fromCapitalized = minOf(event.interestPaid, cap)
                        cap -= fromCapitalized
                        acc -= event.interestPaid - fromCapitalized
                        principal -= event.principalPaid
                        interestPaid = Math.addExact(interestPaid, event.interestPaid)
                        principalPaid = Math.addExact(principalPaid, event.principalPaid)
                    }
                    is AdjustmentEvent -> {
                        if (event.amount >= 0) {
                            acc = Math.addExact(acc, event.amount)
                        } else {
                            val waived = Math.negateExact(event.amount)
                            if (waived > interestDue) {
                                throw DomainException(DomainError.InconsistentHistory("adjustment ${event.id} waives more interest than is owed on ${event.date}"))
                            }
                            val fromAccrued = minOf(waived, acc)
                            acc -= fromAccrued
                            cap -= waived - fromAccrued
                        }
                        interestAdjusted = Math.addExact(interestAdjusted, event.amount)
                    }
                }
                capitalized = BigDecimal.valueOf(cap)
                accrued = BigDecimal.valueOf(acc)
                lastCapAfter = cap
                lastInterestAfter = cap + acc
                results += EventResult(
                    eventId = event.id,
                    date = event.date,
                    interestDueBefore = interestDue,
                    interestGenerated = generated,
                    capitalizedGenerated = capGenerated,
                    principalBefore = principalBefore,
                    principalAfter = principal,
                    interestAfter = cap + acc,
                )
            }
        }

        val finalConfig = configAt(configs, asOf)
        val overdueNow = isOverdueRate(finalConfig, fixedMaturity, asOf)
        return AccrualResult(
            asOfDate = asOf,
            outstandingPrincipal = principal,
            capitalizedInterest = roundToPaise(capitalized),
            accruedInterest = roundToPaise(accrued),
            interestPaid = interestPaid,
            principalPaid = principalPaid,
            interestAdjusted = interestAdjusted,
            effectiveRate = EffectiveRate(
                ratePercent = if (overdueNow) finalConfig.overdueRate!! else finalConfig.rate,
                ratePeriod = finalConfig.ratePeriod,
                customPeriodDays = finalConfig.customPeriodDays,
                isOverdueRate = overdueNow,
            ),
            nextCompoundingDate = if (compounding && first.compoundingFrequency != CompoundingFrequency.NONE) {
                CompoundingSchedule.nextBoundaryAfter(lending, first.compoundingFrequency, asOf)
            } else {
                null
            },
            eventResults = results,
        )
    }

    private fun configAt(configs: List<InterestConfiguration>, date: LocalDate): InterestConfiguration =
        configs.last { !it.effectiveDate.isAfter(date) }

    /** The overdue rate replaces the standard rate for interest accruing on/after the maturity date. */
    private fun isOverdueRate(cfg: InterestConfiguration, maturity: LocalDate?, date: LocalDate): Boolean =
        maturity != null && !date.isBefore(maturity) && cfg.overdueRateEnabled && cfg.overdueRate != null

    internal fun roundToPaise(value: BigDecimal): Long = value.setScale(0, RoundingMode.HALF_UP).longValueExact()
}
