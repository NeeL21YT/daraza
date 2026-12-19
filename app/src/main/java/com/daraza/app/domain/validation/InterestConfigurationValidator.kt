package com.daraza.app.domain.validation

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.finance.InterestRateConverter
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import java.math.BigDecimal

/** Rejects incompatible or unsafe interest terms BEFORE they can be saved. */
object InterestConfigurationValidator {
    /** Highest accepted nominal annual rate, in percent. */
    val MAX_ANNUAL_PERCENT: BigDecimal = BigDecimal(1000)
    const val MAX_RATE_DECIMAL_PLACES = 6
    const val MAX_CUSTOM_PERIOD_DAYS = 3650

    fun validate(config: InterestConfiguration): DomainResult<InterestConfiguration> {
        if (config.id.isBlank()) return DomainError.InvalidInterestConfiguration("id is required").asFailure()
        validateRate(config.rate, config)?.let { return it.asFailure() }

        when (config.ratePeriod) {
            InterestRatePeriod.CUSTOM -> {
                val days = config.customPeriodDays
                if (days == null || days !in 1..MAX_CUSTOM_PERIOD_DAYS) {
                    return DomainError.InvalidInterestConfiguration("a CUSTOM rate period needs 1 to $MAX_CUSTOM_PERIOD_DAYS days").asFailure()
                }
            }
            else -> if (config.customPeriodDays != null) {
                return DomainError.InvalidInterestConfiguration("customPeriodDays is only allowed with the CUSTOM rate period").asFailure()
            }
        }

        when (config.calculationType) {
            InterestCalculationType.SIMPLE -> if (config.compoundingFrequency != CompoundingFrequency.NONE) {
                return DomainError.InvalidInterestConfiguration("simple interest cannot have a compounding frequency").asFailure()
            }
            InterestCalculationType.COMPOUND -> if (config.compoundingFrequency == CompoundingFrequency.NONE) {
                return DomainError.InvalidInterestConfiguration("compound interest needs a compounding frequency").asFailure()
            }
        }

        if (config.overdueRateEnabled) {
            val overdue = config.overdueRate
                ?: return DomainError.InvalidInterestConfiguration("an overdue rate is required when the overdue rate is enabled").asFailure()
            validateRate(overdue, config)?.let { return it.asFailure() }
        } else if (config.overdueRate != null) {
            return DomainError.InvalidInterestConfiguration("an overdue rate was given but the overdue rate is not enabled").asFailure()
        }
        return config.asSuccess()
    }

    /**
     * A later configuration (a rate change) may change the rate, rate period, overdue terms and allocation policy,
     * but not the calculation type, compounding frequency or day-count convention, and must start after the current one.
     */
    fun validateRateChange(current: InterestConfiguration, next: InterestConfiguration): DomainResult<InterestConfiguration> {
        if (current.calculationType != next.calculationType ||
            current.compoundingFrequency != next.compoundingFrequency ||
            current.dayCountConvention != next.dayCountConvention
        ) {
            return DomainError.InvalidInterestConfiguration(
                "a rate change cannot alter the calculation type, compounding frequency or day-count convention",
            ).asFailure()
        }
        if (!next.effectiveDate.isAfter(current.effectiveDate)) {
            return DomainError.InvalidInterestConfiguration("the new rate must take effect after the current one (${current.effectiveDate})").asFailure()
        }
        return validate(next)
    }

    private fun validateRate(rate: BigDecimal, config: InterestConfiguration): DomainError? {
        if (rate.signum() < 0) return DomainError.InvalidInterestRate("rate cannot be negative")
        if (rate.signum() > 0 && rate.stripTrailingZeros().scale() > MAX_RATE_DECIMAL_PLACES) {
            return DomainError.InvalidInterestRate("at most $MAX_RATE_DECIMAL_PLACES decimal places are supported")
        }
        // The period checks above guarantee customPeriodDays is valid when needed; guard anyway.
        if (config.ratePeriod == InterestRatePeriod.CUSTOM && (config.customPeriodDays ?: 0) <= 0) {
            return DomainError.InvalidInterestConfiguration("a CUSTOM rate period needs a positive number of days")
        }
        val annualPercent = InterestRateConverter
            .annualRate(rate, config.ratePeriod, config.customPeriodDays, config.dayCountConvention)
            .toBigDecimal().movePointRight(2)
        if (annualPercent > MAX_ANNUAL_PERCENT) {
            return DomainError.InvalidInterestRate("this rate is equivalent to more than ${MAX_ANNUAL_PERCENT.toPlainString()}% a year")
        }
        return null
    }
}
