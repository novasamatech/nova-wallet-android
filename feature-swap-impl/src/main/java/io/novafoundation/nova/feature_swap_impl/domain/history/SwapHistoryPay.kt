package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigDecimal

sealed interface SwapHistoryPay {

    sealed interface Known : SwapHistoryPay {
        val amount: BigDecimal
    }

    data object Unknown : SwapHistoryPay

    data class Estimated(override val amount: BigDecimal) : Known

    data class Paid(override val amount: BigDecimal) : Known
}
