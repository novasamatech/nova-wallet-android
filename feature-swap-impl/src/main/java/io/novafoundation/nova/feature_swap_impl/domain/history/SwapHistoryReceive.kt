package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigDecimal

sealed interface SwapHistoryReceive {

    data class Estimated(val amount: BigDecimal) : SwapHistoryReceive

    data class Received(val amount: BigDecimal) : SwapHistoryReceive

    data class Refunded(val amount: BigDecimal) : SwapHistoryReceive

    data object Unknown : SwapHistoryReceive
}
