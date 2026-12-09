package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal

data class SwapHistoryEntry(
    val id: SwapHistoryItemId,
    val createdAt: Long?,
    val assetIn: FullChainAssetId,
    val assetOut: FullChainAssetId,
    val amountIn: BigDecimal,
    val receive: SwapHistoryReceive,
    val status: Status,
) {

    enum class Status {
        PENDING, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN
    }

    val isActive: Boolean
        get() = when (status) {
            Status.PENDING, Status.ON_HOLD, Status.UNKNOWN -> true
            Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED -> false
        }
}
