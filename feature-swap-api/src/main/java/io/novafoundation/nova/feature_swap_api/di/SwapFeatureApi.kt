package io.novafoundation.nova.feature_swap_api.di

import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import io.novafoundation.nova.feature_swap_api.data.history.SwapTransferFilterFactory
import io.novafoundation.nova.feature_swap_api.domain.interactor.SwapAvailabilityInteractor
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsProvider
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapFlowScopeAggregator
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettingsStateProvider

interface SwapFeatureApi {

    val swapTokenSelectionCommunicator: SwapTokenSelectionCommunicator

    val swapService: SwapService

    val swapExecutionTracking: SwapExecutionTracking

    val swapSettingsStateProvider: SwapSettingsStateProvider

    val swapAvailabilityInteractor: SwapAvailabilityInteractor

    val swapHistoryDetailsProvider: SwapHistoryDetailsProvider

    val swapRateFormatter: SwapRateFormatter

    val swapFlowScopeAggregator: SwapFlowScopeAggregator

    val swapTransferFilterFactory: SwapTransferFilterFactory
}
