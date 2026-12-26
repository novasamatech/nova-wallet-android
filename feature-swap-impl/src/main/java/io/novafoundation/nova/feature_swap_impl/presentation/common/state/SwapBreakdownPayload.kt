package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import android.os.Parcelable
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import kotlinx.parcelize.Parcelize

sealed interface SwapBreakdownPayload : Parcelable {

    @Parcelize
    data class Operation(val operation: SwapOperationPayload) : SwapBreakdownPayload

    @Parcelize
    data class History(val swapId: String, val firstStep: Int = 0, val lastStep: Int? = null) : SwapBreakdownPayload
}
