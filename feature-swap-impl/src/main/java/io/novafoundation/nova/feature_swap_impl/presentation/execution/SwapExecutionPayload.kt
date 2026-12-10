package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.os.Parcelable
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import kotlinx.parcelize.Parcelize

// TODO(NW-2529): Once startSwap() handles all routes, replace OnChain and External with SwapOperationPayload for navigation.
// Let the domain layer create and restore swapId and orderAttemptId.
sealed interface SwapExecutionPayload : Parcelable {

    val operation: SwapOperationPayload

    @Parcelize
    data class OnChain(
        override val operation: SwapOperationPayload,
        val swapId: String,
    ) : SwapExecutionPayload

    @Parcelize
    data class External(override val operation: SwapOperationPayload, val orderAttemptId: String) : SwapExecutionPayload
}
