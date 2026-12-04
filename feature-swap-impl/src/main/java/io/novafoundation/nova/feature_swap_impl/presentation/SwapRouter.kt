package io.novafoundation.nova.feature_swap_impl.presentation

import kotlinx.coroutines.flow.Flow
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.navigation.ReturnableRouter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationPayload

interface SwapRouter : ReturnableRouter {

    fun openSwapConfirmation(payload: SwapConfirmationPayload)

    fun openSwapRoute(payload: SwapOperationPayload)

    fun openSwapFee(payload: SwapOperationPayload)

    fun openSwapExecution(payload: SwapOperationPayload)

    fun observeSwapRetries(): Flow<SwapSettingsPayload.RepeatOperation>

    fun openRetrySwap(payload: SwapSettingsPayload.RepeatOperation)

    fun finishSwap(returnToTab: Boolean)

    fun openMain()
}
