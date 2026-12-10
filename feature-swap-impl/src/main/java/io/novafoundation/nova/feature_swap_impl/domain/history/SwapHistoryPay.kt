package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigDecimal

sealed interface SwapHistoryPay {

    val amount: BigDecimal

    data class Estimated(override val amount: BigDecimal) : SwapHistoryPay

    data class Paid(override val amount: BigDecimal) : SwapHistoryPay
}
