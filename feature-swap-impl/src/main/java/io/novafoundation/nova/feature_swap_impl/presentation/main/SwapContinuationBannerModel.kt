package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

internal data class SwapContinuationBannerModel(
    val id: SwapHistoryItemId,
    val details: Details?,
) {

    data class Details(
        val pair: String,
        val tokenIcon: Icon,
        val chainIcon: String?,
    )
}

internal fun mapSwapContinuationBanner(
    id: SwapHistoryItemId,
    assets: SwapAssetsView.Model?,
    resourceManager: ResourceManager,
): SwapContinuationBannerModel {
    val details = assets?.let {
        SwapContinuationBannerModel.Details(
            pair = resourceManager.getString(R.string.swap_history_pair, it.assetIn.amount.token, it.assetOut.amount.token),
            tokenIcon = it.assetOut.assetIcon,
            chainIcon = it.assetOut.chainUi?.icon,
        )
    }

    return SwapContinuationBannerModel(id = id, details = details)
}
