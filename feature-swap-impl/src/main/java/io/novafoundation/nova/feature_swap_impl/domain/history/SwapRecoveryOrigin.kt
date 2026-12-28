package io.novafoundation.nova.feature_swap_impl.domain.history

sealed interface SwapRecoveryOrigin {

    data object Unknown : SwapRecoveryOrigin

    data class Executed(val blockHash: String, val messageId: String?) : SwapRecoveryOrigin

    data class Failed(val blockHash: String) : SwapRecoveryOrigin
}
