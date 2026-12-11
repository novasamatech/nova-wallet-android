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
     * so a swap screen asks the router instead of reading the navigation state itself. While a screen covers the
     * main screen and its tabs are detached, answers with the tab that was selected when they were; false if the
     * tabs were never attached.
     */
    fun isSwapsTabSelected(): Boolean

    /** Emits when a swap finished with [finishSwap] returned the user to the tab form. */
    fun observeSwapCompletions(): Flow<Unit>

    fun finishSwap(returnToTab: Boolean)

    fun openMain()
}
