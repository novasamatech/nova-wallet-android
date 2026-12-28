package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.utils.asTokenSymbol
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

class SwapExchangerQuoteAnalyticsTest {

    private val analyticsService = mock(AnalyticsService::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val analytics = SwapExchangerQuoteAnalytics(analyticsService, chainRegistry)

    private val dot = asset("DOT")

    private val btc = asset("BTC")

    private val external = mock(SwapGraphEdge::class.java)

    private val onChain = mock(OnChainSwapEdge::class.java)

    @Test
    fun `an exchanger quote is reported once per ordered pair`() = runTest {
        stubChains()
        analytics.quoteShown(quote(dot, btc, external))
        analytics.quoteShown(quote(dot, btc, external))
        analytics.quoteShown(quote(btc, dot, onChain, external))

        verifyShown(assetIn = "DOT", assetOut = "BTC", routeKind = "exchanger")
        verifyShown(assetIn = "BTC", assetOut = "DOT", routeKind = "mixed")
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `an on-chain quote stays silent`() = runTest {
        analytics.quoteShown(quote(dot, btc, onChain))

        verifyNoInteractions(analyticsService)
    }

    private fun verifyShown(assetIn: String, assetOut: String, routeKind: String) {
        val expected = mapOf(
            "asset_in" to assetIn,
            "asset_out" to assetOut,
            "network_in" to "$assetIn network",
            "network_out" to "$assetOut network",
            "route_kind" to routeKind,
        )
        verify(analyticsService).track(argThat { it.name == "swap_exchanger_quote_shown" && it.properties == expected })
    }

    private suspend fun stubChains() {
        for (symbol in listOf("DOT", "BTC")) {
            val chain = mock(Chain::class.java)
            whenever(chain.name).thenReturn("$symbol network")
            whenever(chainRegistry.getChain(symbol)).thenReturn(chain)
        }
    }

    private fun asset(symbol: String): Chain.Asset {
        val asset = mock(Chain.Asset::class.java)
        whenever(asset.chainId).thenReturn(symbol)
        whenever(asset.symbol).thenReturn(symbol.asTokenSymbol())
        return asset
    }

    private fun quote(assetIn: Chain.Asset, assetOut: Chain.Asset, vararg edges: SwapGraphEdge): SwapQuote {
        val path = edges.map { edge ->
            val quoted = mock(QuotedEdge::class.java) as QuotedEdge<SwapGraphEdge>
            whenever(quoted.edge).thenReturn(edge)
            quoted
        }
        val quotedPath = mock(QuotedPath::class.java) as QuotedPath<SwapGraphEdge>
        whenever(quotedPath.path).thenReturn(path)
        val quote = mock(SwapQuote::class.java)
        whenever(quote.assetIn).thenReturn(assetIn)
        whenever(quote.assetOut).thenReturn(assetOut)
        whenever(quote.quotedPath).thenReturn(quotedPath)
        whenever(quote.hasExternalStep).thenReturn(edges.any { it !is OnChainSwapEdge })
        return quote
    }
}
