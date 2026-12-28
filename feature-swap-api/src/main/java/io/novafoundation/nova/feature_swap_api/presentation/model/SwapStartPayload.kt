package io.novafoundation.nova.feature_swap_api.presentation.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

sealed interface SwapStartPayload : Parcelable {

    @Parcelize
    data object New : SwapStartPayload

    // Only an explicit Continue targets saved work. Repeat always starts a new operation.
    @Parcelize
    data class Continue(
        val swapId: String,
        val orderAttemptId: String,
        val firstStep: Int,
        val order: Order,
    ) : SwapStartPayload

    sealed interface Order : Parcelable {

        @Parcelize
        data object New : Order

        @Parcelize
        data class Interrupted(val previousAttemptId: String) : Order

        @Parcelize
        data object Unpaid : Order
    }
}
