package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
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
) {

    enum class Status {
        AWAITING_DEPOSIT, CONFIRMING, EXCHANGING, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN, DEPOSIT_FAILED, DEPOSIT_BLOCKED
    }

    val isFinished: Boolean
        get() = when (status) {
            Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED -> true
            Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN, Status.DEPOSIT_BLOCKED -> false
        }
}

fun ExternalSwapExecution.toHistoryStatus(): SwapHistoryEntry.Status = when (status) {
    ExternalSwapExecution.Status.AWAITING_DEPOSIT, ExternalSwapExecution.Status.CONFIRMING, ExternalSwapExecution.Status.EXCHANGING -> {
        SwapHistoryEntry.Status.PENDING
    }
    ExternalSwapExecution.Status.COMPLETED -> SwapHistoryEntry.Status.COMPLETED
    ExternalSwapExecution.Status.REFUNDED -> SwapHistoryEntry.Status.REFUNDED
    ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.DEPOSIT_FAILED, ExternalSwapExecution.Status.DEPOSIT_BLOCKED -> {
        SwapHistoryEntry.Status.FAILED
    }
    ExternalSwapExecution.Status.ON_HOLD -> SwapHistoryEntry.Status.ON_HOLD
    ExternalSwapExecution.Status.EXPIRED -> SwapHistoryEntry.Status.EXPIRED
    ExternalSwapExecution.Status.UNKNOWN -> SwapHistoryEntry.Status.UNKNOWN
}
