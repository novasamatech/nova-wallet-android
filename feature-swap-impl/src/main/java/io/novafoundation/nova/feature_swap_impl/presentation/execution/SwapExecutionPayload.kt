package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.os.Parcelable
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import kotlinx.parcelize.Parcelize

sealed interface SwapExecutionPayload : Parcelable {

    val operation: SwapOperationPayload

    @Parcelize
    data class OnChain(override val operation: SwapOperationPayload) : SwapExecutionPayload

    @Parcelize
    data class External(override val operation: SwapOperationPayload, val orderAttemptId: String) : SwapExecutionPayload
}
