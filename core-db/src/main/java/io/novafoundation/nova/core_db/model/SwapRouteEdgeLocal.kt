package io.novafoundation.nova.core_db.model

data class SwapRouteEdgeLocal(
    val exchangeType: SwapExchangeTypeLocal,
    val assetIn: AssetAndChainId,
    val assetOut: AssetAndChainId,
    val poolId: String?,
)
