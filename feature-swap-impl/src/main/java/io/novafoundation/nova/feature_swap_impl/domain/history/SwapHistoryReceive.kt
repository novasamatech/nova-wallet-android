package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import java.math.BigDecimal

sealed interface SwapHistoryReceive {

    data class Estimated(val amount: BigDecimal) : SwapHistoryReceive

    data class Received(val amount: BigDecimal) : SwapHistoryReceive

    data class Refunded(val amount: BigDecimal) : SwapHistoryReceive

    data object Unknown : SwapHistoryReceive
}

internal fun ExternalSwapExecution.historyReceive(): SwapHistoryReceive = when (status) {
    Status.COMPLETED -> actualReceiveAmount?.let(SwapHistoryReceive::Received) ?: SwapHistoryReceive.Unknown
    Status.REFUNDED -> refundAmount?.let(SwapHistoryReceive::Refunded) ?: SwapHistoryReceive.Unknown
    Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> SwapHistoryReceive.Unknown
    Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN -> SwapHistoryReceive.Estimated(expectedReceiveAmount)
}
