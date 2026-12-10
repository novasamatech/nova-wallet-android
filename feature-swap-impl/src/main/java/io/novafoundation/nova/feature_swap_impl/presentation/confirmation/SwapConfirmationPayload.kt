package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.os.Parcelable
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import kotlinx.parcelize.Parcelize

@Parcelize
class SwapConfirmationPayload(
    val operation: SwapOperationPayload,
    val orderAttemptId: String,
    val swapId: String,
) : Parcelable
