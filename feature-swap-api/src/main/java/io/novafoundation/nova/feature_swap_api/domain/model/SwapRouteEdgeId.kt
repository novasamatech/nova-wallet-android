package io.novafoundation.nova.feature_swap_api.domain.model

import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId

data class SwapRouteEdgeId(
    val from: FullChainAssetId,
    val to: FullChainAssetId,
    val exchangeType: SwapExchangeType,
    val pool: String?,
)

fun SwapGraphEdge.routeId() = SwapRouteEdgeId(from, to, exchangeType, poolId?.identifier)
