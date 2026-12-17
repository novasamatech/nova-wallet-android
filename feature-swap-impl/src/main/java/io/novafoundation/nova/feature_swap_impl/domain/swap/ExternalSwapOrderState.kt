package io.novafoundation.nova.feature_swap_impl.domain.swap

import java.math.BigDecimal

sealed interface ExternalSwapOrderState {

    data object NotStarted : ExternalSwapOrderState

    data object CreationPending : ExternalSwapOrderState

    data object Created : ExternalSwapOrderState

    data object ReviewDeposit : ExternalSwapOrderState

    data object Simulated : ExternalSwapOrderState

    data object DepositSigning : ExternalSwapOrderState

    data object DepositSubmissionUnknown : ExternalSwapOrderState

    data object DepositSubmitted : ExternalSwapOrderState

    data object DepositRejected : ExternalSwapOrderState

    data object DepositBlocked : ExternalSwapOrderState

    data class OutsideSwapLimits(
        val payAmount: BigDecimal,
        val receiveAmount: BigDecimal,
    ) : ExternalSwapOrderState
}
