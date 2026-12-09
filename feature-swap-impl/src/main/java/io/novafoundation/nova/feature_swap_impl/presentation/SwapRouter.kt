package io.novafoundation.nova.feature_swap_impl.presentation

import kotlinx.coroutines.flow.Flow
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.navigation.ReturnableRouter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload

interface SwapRouter : ReturnableRouter {

    fun openSwapConfirmation(payload: SwapOperationPayload)

    fun openSwapRoute(payload: SwapOperationPayload)

    fun openSwapFee(payload: SwapOperationPayload)

    fun openSwapExecution(payload: SwapOperationPayload)

    fun observeSwapRetries(): Flow<SwapSettingsPayload.RepeatOperation>

    fun openRetrySwap(payload: SwapSettingsPayload.RepeatOperation)

    /**
     * Whether the main screen's bottom navigation shows the Swaps tab. The tab graph belongs to the app module,
     * so a swap screen asks the router instead of reading the navigation state itself. False before the tabs are
     * attached and after the main screen's view is destroyed.
     */
    fun isSwapsTabSelected(): Boolean

    /** Emits when a swap finished with [finishSwap] returned the user to the tab form. */
    fun observeSwapCompletions(): Flow<Unit>

    fun finishSwap(returnToTab: Boolean)

    fun openMain()
}
