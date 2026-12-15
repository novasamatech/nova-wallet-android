package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload

internal fun SwapHistoryRepeat.toPayload(metaAccountId: Long, slippage: Double) = SwapSettingsPayload.RepeatOperation(
    assetIn = assetIn.toAssetPayload(),
    assetOut = assetOut.toAssetPayload(),
    amount = amountInPlanks,
    direction = SwapDirectionParcel.SPECIFIED_IN,
    source = SwapEntryPoint.RETRY,
    metaAccountId = metaAccountId,
    slippage = slippage
)
