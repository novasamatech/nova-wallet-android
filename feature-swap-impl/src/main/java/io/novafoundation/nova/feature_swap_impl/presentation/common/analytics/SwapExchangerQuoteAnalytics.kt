package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/** Reports each ordered pair once per swap form, however often its quote refreshes. */
@ScreenScope
class SwapExchangerQuoteAnalytics @Inject constructor(
    private val analyticsService: AnalyticsService,
    private val chainRegistry: ChainRegistry,
) {

    private val shownPairs = ConcurrentHashMap.newKeySet<Pair<FullChainAssetId, FullChainAssetId>>()

    suspend fun quoteShown(quote: SwapQuote) {
        if (!quote.hasExternalStep || !shownPairs.add(quote.assetIn.fullId to quote.assetOut.fullId)) return

        analyticsService.trackSwapEvent {
            AnalyticsEvent.SwapExchangerQuoteShown(
                assetIn = quote.assetIn.symbol.value,
                assetOut = quote.assetOut.symbol.value,
                networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
                networkOut = chainRegistry.getChain(quote.assetOut.chainId).name,
                routeKind = quote.toAnalyticsRouteKind(),
            )
        }
    }
}
