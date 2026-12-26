package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView

class SwapDetailAssetsModel(
    val assetIn: SwapAssetView.Model?,
    val assetOut: SwapAssetView.Model?,
)
