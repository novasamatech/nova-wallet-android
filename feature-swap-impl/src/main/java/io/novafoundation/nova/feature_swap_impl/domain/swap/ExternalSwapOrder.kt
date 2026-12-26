package io.novafoundation.nova.feature_swap_impl.domain.swap

import java.math.BigDecimal

sealed interface ExternalSwapOrder {

    data object CreationPending : ExternalSwapOrder

    data object Simulated : ExternalSwapOrder

    sealed interface Created : ExternalSwapOrder {

        val orderId: String
    }

    data class AwaitingDeposit(
        override val orderId: String,
        val depositAddress: String,
        val payAmount: BigDecimal,
        val receiveAmount: BigDecimal,
        val pollAfterSeconds: Int,
    ) : Created

    data class Blocked(override val orderId: String, val reason: BlockReason) : Created

    data class OutsideSwapLimits(
        override val orderId: String,
        val payAmount: BigDecimal,
        val receiveAmount: BigDecimal,
    ) : Created

    data class Signing(val order: AwaitingDeposit, val owner: String) : ExternalSwapOrder

    data object SubmissionUnknown : ExternalSwapOrder

    data object Submitted : ExternalSwapOrder

    data object Rejected : ExternalSwapOrder

    enum class BlockReason {
        INCOMPLETE_RESPONSE, INVALID_DEPOSIT_ADDRESS, ADDRESS_MISMATCH, INVALID_AMOUNT, NOT_AWAITING_DEPOSIT
    }
}
