package io.novafoundation.nova.feature_swap_impl.presentation

import kotlinx.coroutines.flow.Flow
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.navigation.ReturnableRouter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionPayload
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationPayload

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

interface SwapRouter : ReturnableRouter {

    fun openSwapHistory()

    fun openSwapHistoryDetails(id: SwapHistoryItemId)

    fun openSwapConfirmation(payload: SwapConfirmationPayload)

    fun openSwapRoute(payload: SwapOperationPayload)

    fun openSwapFee(payload: SwapOperationPayload)

    fun openSwapExecution(payload: SwapExecutionPayload)

    fun openAssetDetails(assetPayload: AssetPayload)

    fun observeSwapRetries(): Flow<SwapSettingsPayload.RepeatOperation>

    fun openRetrySwap(payload: SwapSettingsPayload.RepeatOperation)

    fun finishSwap(returnToTab: Boolean)

    fun openMain()
}
