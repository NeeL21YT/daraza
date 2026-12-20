package com.daraza.app.ai.action

import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json

@Serializable
data class CardRow(val label: String, val value: String, val emphasis: Boolean = false)

/** What the user sees before confirming. Built from Stage 2 engine output, never from model text. */
@Serializable
data class ConfirmationCard(val title: String, val rows: List<CardRow>, val notes: List<String> = emptyList())

/**
 * A financial change the assistant PROPOSES. It is only data: it cannot execute itself. The only code that can turn it into a
 * database change is `FinancialActionCoordinator.confirm`, which the UI calls when the user taps Confirm. [id] doubles as the
 * idempotency key, so confirming the same proposal twice (double tap, retry, restart) can never create two records.
 */
@Serializable
sealed interface ProposedAction {
    val id: String
    val card: ConfirmationCard
}

@Serializable @SerialName("add_borrower")
data class AddBorrowerAction(
    override val id: String,
    val name: String,
    val phoneNumber: String? = null,
    override val card: ConfirmationCard,
) : ProposedAction

@Serializable @SerialName("create_loan")
data class CreateLoanAction(
    override val id: String,
    /** Null when [newBorrowerName] is set: the borrower is created together with the loan. */
    val borrowerId: String? = null,
    val newBorrowerName: String? = null,
    val borrowerName: String,
    val principalPaise: Long,
    val lendingDate: String,
    val rate: String,
    val ratePeriod: InterestRatePeriod,
    val customPeriodDays: Int? = null,
    val calculationType: InterestCalculationType = InterestCalculationType.SIMPLE,
    val compounding: CompoundingFrequency = CompoundingFrequency.NONE,
    val loanType: LoanType = LoanType.OPEN_ENDED,
    val maturityDate: String? = null,
    override val card: ConfirmationCard,
) : ProposedAction

@Serializable @SerialName("record_repayment")
data class RecordRepaymentAction(
    override val id: String,
    val loanId: String,
    val borrowerName: String,
    val amountPaise: Long,
    val date: String,
    override val card: ConfirmationCard,
    val principalBasis: InterestPrincipalBasis? = null,
) : ProposedAction

@Serializable @SerialName("edit_loan")
data class EditLoanAction(
    override val id: String,
    val loanId: String,
    val borrowerId: String,
    val borrowerName: String,
    val expectedVersion: Long,
    val lendingDate: String,
    val termsEditable: Boolean,
    val currentPrincipalPaise: Long,
    val newPrincipalPaise: Long? = null,
    val currentLoanType: LoanType = LoanType.OPEN_ENDED,
    val currentMaturityDate: String? = null,
    val newMaturityDate: String? = null,
    val currentRate: String,
    val currentRatePeriod: InterestRatePeriod,
    val currentCustomPeriodDays: Int? = null,
    val newRate: String? = null,
    val newRatePeriod: InterestRatePeriod? = null,
    val newCustomPeriodDays: Int? = null,
    val rateEffectiveDate: String? = null,
    override val card: ConfirmationCard,
    val clearMaturityDate: Boolean = false,
) : ProposedAction

enum class ActionStatus { PENDING, EXECUTED, CANCELLED, FAILED, SUPERSEDED }

object ActionCodec {
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }
    fun encode(action: ProposedAction): String = json.encodeToString(ProposedAction.serializer(), action)
    fun decode(text: String): ProposedAction? = try { json.decodeFromString(ProposedAction.serializer(), text) } catch (_: Exception) { null }
}
