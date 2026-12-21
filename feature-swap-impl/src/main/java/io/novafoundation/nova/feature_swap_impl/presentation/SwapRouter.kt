package io.novafoundation.nova.feature_swap_impl.presentation

import kotlinx.coroutines.flow.Flow
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.navigation.ReturnableRouter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload

interface SwapRouter : ReturnableRouter {

    fun openSwapHistory()

    fun openSwapHistoryDetails(id: SwapHistoryItemId)

    fun showSwapInHistory(id: SwapHistoryItemId)

    fun openSwapConfirmation(payload: SwapOperationPayload)

    fun openSwapRoute(payload: SwapBreakdownPayload)

    fun openSwapFee(payload: SwapBreakdownPayload)

    fun openSwapExecution(payload: SwapOperationPayload)

    fun openAssetDetails(assetPayload: AssetPayload)

    fun observeSwapRetries(): Flow<SwapSettingsPayload.RepeatOperation>

    fun openRetrySwap(payload: SwapSettingsPayload.RepeatOperation)

    fun repeatFromHistory(payload: SwapSettingsPayload.RepeatOperation)

    fun reviewRemainingSwap(payload: SwapOperationPayload)

    fun finishSwap(returnToTab: Boolean)

    fun openMain()
}

internal fun SwapRouter.openSwapHistoryDetailsIfWalletSelected(id: SwapHistoryItemId, selectedMetaAccountId: Long) {
    if (selectedMetaAccountId == id.metaAccountId) {
        openSwapHistoryDetails(id)
    }
}
