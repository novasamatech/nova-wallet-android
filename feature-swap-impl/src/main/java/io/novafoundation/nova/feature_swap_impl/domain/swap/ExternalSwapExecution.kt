package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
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
        AWAITING_DEPOSIT, CONFIRMING, EXCHANGING, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN, DEPOSIT_FAILED
    }

    val isFinished: Boolean
        get() = when (status) {
            Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED -> true
            Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN -> false
        }
}
