package io.novafoundation.nova.feature_swap_impl.presentation.common.route

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger

class SwapRouteFormatterTest {

    private val registry = mock(ChainRegistry::class.java)

    private val formatter = RealSwapRouteFormatter(registry)

    @Test
    fun `one network route remains visible for local swaps`() = runBlocking {
        assertEquals(listOf("A"), route("A", "A", "A"))
    }

    @Test
    fun `network transitions retain order including a return to the first chain`() = runBlocking {
        assertEquals(listOf("A", "B", "A"), route("A", "A", "B", "B", "A"))
    }

    @Test
    fun `direct deposit shows the paying network provider and receiving network`() = runBlocking {
        assertEquals(listOf("Asset Hub", "ChangeNOW", "Bittensor"), route("Asset Hub", "Bittensor", externalDeposit = true))
    }

    @Test
    fun `a routed deposit retains the networks before the provider`() = runBlocking {
        assertEquals(
            listOf("Asset Hub", "Hydration", "Asset Hub", "ChangeNOW", "Bittensor"),
            route("Asset Hub", "Hydration", "Asset Hub", "Bittensor", externalDeposit = true)
        )
    }

    @Test
    fun `the provider keeps its exact branded icon and round corners without changing fallback network stops`() {
        val path = listOf(
            SwapRouteEdgeId(
                from = FullChainAssetId(chainId = "hub", assetId = 0),
                to = FullChainAssetId(chainId = "bittensor", assetId = 0),
                exchangeType = SwapExchangeType.EXCHANGER_A,
                pool = null,
            )
        )

        val stops = path.toRouteModel(emptyMap()).stops

        assertEquals(listOf("hub", "ChangeNOW", "bittensor"), stops.map { it.name })
        assertEquals(Icon.FromDrawableRes(R.drawable.ic_swap_changenow), stops[1].icon)
        assertEquals(listOf(0, 6, 0), stops.map { it.iconCornerRadiusDp })
        assertEquals(null, stops.first().icon)
        assertEquals(null, stops.last().icon)
    }

    private suspend fun route(vararg chainIds: String, externalDeposit: Boolean = false): List<String>? {
        val chains = chainIds.distinct().associateWith { id ->
            mock(Chain::class.java).also {
                whenever(it.id).thenReturn(id)
                whenever(it.name).thenReturn(id)
            }
        }
        whenever(registry.chainsById).thenReturn(MutableStateFlow(chains))

        val edges = chainIds.toList().zipWithNext().mapIndexed { index, (from, to) ->
            val edge = mock(SwapGraphEdge::class.java)
            whenever(edge.from).thenReturn(FullChainAssetId(from, 0))
            whenever(edge.to).thenReturn(FullChainAssetId(to, 1))
            val isDeposit = externalDeposit && index == chainIds.size - 2
            whenever(edge.exchangeType).thenReturn(if (isDeposit) SwapExchangeType.EXCHANGER_A else SwapExchangeType.HYDRATION)
            QuotedEdge(BigInteger.ONE, BigInteger.ONE, edge)
        }
        val path = QuotedPath(
            direction = SwapDirection.SPECIFIED_IN,
            path = edges,
            roughFeeEstimation = PathRoughFeeEstimation.zero(),
            netAmountOut = BigInteger.ONE,
            requestedAmount = BigInteger.ONE,
        )
        val quote = mock(SwapQuote::class.java)
        whenever(quote.quotedPath).thenReturn(path)

        return formatter.formatSwapRoute(quote)?.stops?.map { it.name }
    }
}
