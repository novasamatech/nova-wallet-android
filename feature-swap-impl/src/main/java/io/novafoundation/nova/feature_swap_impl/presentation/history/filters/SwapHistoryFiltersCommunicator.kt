package io.novafoundation.nova.feature_swap_impl.presentation.history.filters

import android.os.Parcelable
import io.novafoundation.nova.common.navigation.InterScreenCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters
import kotlinx.parcelize.Parcelize

interface SwapHistoryFiltersCommunicator : InterScreenCommunicator<SwapHistoryFiltersCommunicator.Request, SwapHistoryFiltersCommunicator.Response> {

    @Parcelize
    data class Request(val filters: SwapHistoryFilters) : Parcelable

    @Parcelize
    data class Response(val filters: SwapHistoryFilters) : Parcelable
}
