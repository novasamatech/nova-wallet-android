package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class SwapHistoryDetailsPayload(val swapId: String) : Parcelable
