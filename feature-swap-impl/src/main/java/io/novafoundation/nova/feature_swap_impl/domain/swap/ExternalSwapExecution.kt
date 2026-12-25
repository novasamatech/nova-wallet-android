package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.isSimulatedOrderId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.common.utils.isPositive
import java.math.BigDecimal
import java.util.Date

data class ExternalSwapExecution(
    val orderId: String,
    val payAsset: FullChainAssetId,
    val receiveAsset: FullChainAssetId,
    val payAmount: BigDecimal,
    val expectedReceiveAmount: BigDecimal,
    val actualPayAmount: BigDecimal?,
    val actualReceiveAmount: BigDecimal?,
    val refundAmount: BigDecimal?,
    val depositAddress: String?,
    val payoutAddress: String,
    val refundAddress: String,
    val signedHash: String?,
    val depositTxHash: String?,
    val payoutTxHash: String?,
    val refundTxHash: String?,
    val status: Status,
    val pollAfterSeconds: Int?,
    val updatedAt: Date?,
    val signingAddress: String? = null,
    val depositState: DepositState,
    val isClosedByProvider: Boolean = false,
) {

    sealed interface DepositState {

        data object Simulated : DepositState

        data object ReadyToSubmit : DepositState

        data object Signing : DepositState

        data object Submitting : DepositState

        data object Submitted : DepositState

        data object SubmissionUnknown : DepositState

        data object Rejected : DepositState

        data object ProviderConfirmed : DepositState

        data object Closed : DepositState
    }

    enum class Status {
        AWAITING_DEPOSIT, CONFIRMING, EXCHANGING, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN, DEPOSIT_FAILED, DEPOSIT_BLOCKED
    }

    val hasProviderDeposit: Boolean
        get() = depositState == DepositState.ProviderConfirmed || depositTxHash != null || actualPayAmount?.isPositive == true || when (status) {
            Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.COMPLETED, Status.REFUNDED -> true
            Status.AWAITING_DEPOSIT, Status.UNKNOWN, Status.EXPIRED, Status.FAILED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> false
        }

    // A deposit hash or a positive payment can arrive before the provider advances its status.
    val progressStatus: Status
        get() = if (status == Status.AWAITING_DEPOSIT && hasProviderDeposit) Status.CONFIRMING else status

    val isSimulated: Boolean
        get() = isSimulatedOrderId(orderId)

    val hasIncompleteResult: Boolean
        get() = when (status) {
            Status.COMPLETED -> actualReceiveAmount == null || payoutTxHash == null || hasIncompleteDeposit
            Status.REFUNDED -> refundAmount == null || refundTxHash == null || hasIncompleteDeposit
            Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.FAILED, Status.ON_HOLD,
            Status.EXPIRED, Status.UNKNOWN, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> false
        }

    private val hasIncompleteDeposit: Boolean
        get() = actualPayAmount == null || (signedHash == null && depositTxHash == null)

    val isFinished: Boolean
        get() = when (status) {
            Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED -> true
            Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN, Status.DEPOSIT_BLOCKED -> false
        }

    // A deposit that looks failed can still reach the provider, so its order is followed until the provider closes it.
    val awaitsProviderResult: Boolean
        get() = !isFinished || (status == Status.DEPOSIT_FAILED && depositState == DepositState.Rejected && !isClosedByProvider)
}

fun ExternalSwapExecution.toHistoryStatus(): SwapHistoryRecord.Status = status.toHistoryStatus()

internal fun ExternalSwapExecution.Status.toHistoryStatus(): SwapHistoryRecord.Status = when (this) {
    ExternalSwapExecution.Status.AWAITING_DEPOSIT, ExternalSwapExecution.Status.CONFIRMING, ExternalSwapExecution.Status.EXCHANGING -> {
        SwapHistoryRecord.Status.PENDING
    }
    ExternalSwapExecution.Status.COMPLETED -> SwapHistoryRecord.Status.COMPLETED
    ExternalSwapExecution.Status.REFUNDED -> SwapHistoryRecord.Status.REFUNDED
    ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.DEPOSIT_FAILED, ExternalSwapExecution.Status.DEPOSIT_BLOCKED -> {
        SwapHistoryRecord.Status.FAILED
    }
    ExternalSwapExecution.Status.ON_HOLD -> SwapHistoryRecord.Status.ON_HOLD
    ExternalSwapExecution.Status.EXPIRED -> SwapHistoryRecord.Status.EXPIRED
    ExternalSwapExecution.Status.UNKNOWN -> SwapHistoryRecord.Status.UNKNOWN
}
