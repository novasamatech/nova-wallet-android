package io.novafoundation.nova.feature_swap_impl.presentation.common.route

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chainsById

interface SwapRouteFormatter {

    suspend fun formatSwapRoute(quote: SwapQuote): SwapRouteModel?
}

class RealSwapRouteFormatter(
    private val chainRegistry: ChainRegistry
) : SwapRouteFormatter {

    override suspend fun formatSwapRoute(quote: SwapQuote): SwapRouteModel? {
        val path = quote.quotedPath.path
        if (path.isEmpty()) return null

        return path.map { it.edge.routeId() }.toRouteModel(chainRegistry.chainsById())
    }
}

internal fun List<SwapRouteEdgeId>.toRouteModel(chains: Map<ChainId, Chain>): SwapRouteModel {
    fun stop(id: ChainId) = chains[id]?.toRouteStop() ?: SwapRouteModel.Stop(name = id)

    val stops = buildList {
        add(stop(this@toRouteModel.first().from.chainId))
        for (edge in this@toRouteModel) {
            if (edge.exchangeType == SwapExchangeType.EXCHANGER_A) {
                add(
                    SwapRouteModel.Stop(
                        name = ExchangerAAssetExchange.DISPLAY_NAME,
                        icon = Icon.FromDrawableRes(R.drawable.ic_swap_changenow),
                        iconCornerRadiusDp = 6,
                    )
                )
            }
            if (edge.to.chainId != edge.from.chainId) add(stop(edge.to.chainId))
        }
    }
    return SwapRouteModel(stops)
}
