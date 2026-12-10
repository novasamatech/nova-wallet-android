package io.novafoundation.nova.feature_swap_impl.presentation.common.route

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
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

        val chains = chainRegistry.chainsById()
        val stops = buildList {
            add(chains.getValue(path.first().edge.from.chainId).toRouteStop())
            for (step in path) {
                val edge = step.edge
                if (edge.exchangeType == SwapExchangeType.EXCHANGER_A) {
                    // TODO(NW-2501): Use the approved route icon once the design is confirmed.
                    add(SwapRouteModel.Stop(ExchangerAAssetExchange.DISPLAY_NAME))
                }
                if (edge.to.chainId != edge.from.chainId) {
                    add(chains.getValue(edge.to.chainId).toRouteStop())
                }
            }
        }
        return SwapRouteModel(stops)
    }
}
