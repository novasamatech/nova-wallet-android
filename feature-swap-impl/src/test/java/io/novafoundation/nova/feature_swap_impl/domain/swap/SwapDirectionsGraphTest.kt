package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import kotlinx.coroutines.flow.MutableStateFlow
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAssetRole
import java.io.IOException
import kotlinx.coroutines.flow.toList
import io.novafoundation.nova.common.utils.graph.findAllPossibleDestinations
import io.novafoundation.nova.common.utils.graph.findDijkstraPathsBetween
import io.novafoundation.nova.common.utils.graph.numberOfEdges
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapPoolId
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class SwapDirectionsGraphTest {

    private val dot = FullChainAssetId("asset-hub", 0)

    private val usdt = FullChainAssetId("asset-hub", 1)

    private val hydraDot = FullChainAssetId("hydration", 0)

    @Test
    fun `first graph waits for asset hub routes instead of reporting a missing DOT USDT path`() = runTest {
        val assetHubLoaded = CompletableDeferred<Unit>()
        val crossChain = edge(dot, hydraDot)
        val assetHub = edge(dot, usdt)
        val directions = listOf(
            flowOf(listOf(crossChain)),
            flow {
                assetHubLoaded.await()
                emit(listOf(assetHub))
            }
        )

        val graph = async { combineSwapDirections(directions).first().graph }
        runCurrent()
        assertFalse(graph.isCompleted)

        assetHubLoaded.complete(Unit)
        val paths = graph.await().findDijkstraPathsBetween(dot, usdt, limit = 10)
        assertEquals(listOf(listOf(assetHub)), paths)
        assertEquals(2, graph.await().numberOfEdges())
    }

    @Test
    fun `loaded empty exchanges produce an empty graph rather than leaving the quote loading`() = runTest {
        val directions = listOf(flowOf(emptyList<SwapGraphEdge>()), flowOf(emptyList<SwapGraphEdge>()))

        val graph = combineSwapDirections(directions).first().graph

        assertEquals(0, graph.numberOfEdges())
        assertTrue(graph.findDijkstraPathsBetween(dot, usdt, limit = 10).isEmpty())
    }

    @Test
    fun `no exchanges also produces a completed empty graph`() = runTest {
        assertEquals(0, combineSwapDirections(emptyList()).first().graph.numberOfEdges())
    }

    @Test
    fun `cancelling the graph collection cancels pending exchange loading`() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val pending = flow<List<SwapGraphEdge>> {
            started.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val graph = async { combineSwapDirections(listOf(pending)).first().graph }
        started.await()

        graph.cancelAndJoin()

        assertTrue(cancelled.isCompleted)
    }

    @Test
    fun `a terminal hop permits Hydration to TAO but never TAO as a transit stop`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val xcm = edge(hydraDot, dot)
        val provider = edge(dot, tao).also { `when`(it.isTerminal).thenReturn(true) }
        val afterTao = edge(tao, usdt)
        val graph = combineSwapDirections(listOf(flowOf(listOf(xcm, provider, afterTao)))).first().graph

        val releaseGraph = combineSwapDirections(listOf(flowOf(listOf(xcm, provider)))).first().graph
        assertEquals(setOf(hydraDot, dot), releaseGraph.assetsForRole(SwapAssetRole.PAY))
        assertEquals(setOf(dot, tao), releaseGraph.assetsForRole(SwapAssetRole.RECEIVE))
        assertEquals(listOf(listOf(provider)), graph.findDijkstraPathsBetween(dot, tao, 1))
        assertEquals(listOf(listOf(xcm, provider)), graph.findDijkstraPathsBetween(hydraDot, tao, 1))
        assertTrue(graph.findDijkstraPathsBetween(hydraDot, usdt, 1).isEmpty())
        assertEquals(setOf(dot, tao), graph.findAllPossibleDestinations(hydraDot))

        val regular = edge(dot, tao)
        val parallel = combineSwapDirections(listOf(flowOf(listOf(xcm, provider, regular, afterTao)))).first().graph
        assertTrue(usdt in parallel.findAllPossibleDestinations(hydraDot))
        assertEquals(listOf(listOf(xcm, regular, afterTao)), parallel.findDijkstraPathsBetween(hydraDot, usdt, 1))
    }

    @Test
    fun `picker can use on-chain directions while a TAO quote awaits the provider`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val xcm = edge(hydraDot, dot)
        val provider = edge(dot, tao)
        val response = CompletableDeferred<List<SwapGraphEdge>>()
        val graph = combineSwapDirections(listOf(flowOf(listOf(xcm))), loadExternalDirections { response.await() })
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        assertEquals(listOf(listOf(xcm)), graph.first().graph.findDijkstraPathsBetween(hydraDot, dot, 1))
        assertEquals(setOf(dot), graph.readyForPair(hydraDot, dot, filter).first().graph.findAllPossibleDestinations(hydraDot))
        val pending = async { graph.readyForPair(hydraDot, tao, filter).first() }
        runCurrent()
        assertFalse(pending.isCompleted)
        response.complete(listOf(provider))
        assertEquals(listOf(listOf(xcm, provider)), pending.await().graph.findDijkstraPathsBetween(hydraDot, tao, 1))
    }

    @Test
    fun `selected route accepts direct and multi-hop paths for the quoted pair`() {
        val direct = edge(dot, usdt).routeId()
        val first = edge(dot, hydraDot).routeId()
        val last = edge(hydraDot, usdt).routeId()

        RouteScope.Selected(listOf(direct)).requireValidFor(dot, usdt)
        RouteScope.Selected(listOf(first, last)).requireValidFor(dot, usdt)
    }

    @Test
    fun `selected route rejects missing steps mismatched endpoints and an early arrival`() {
        val direct = edge(dot, usdt).routeId()
        val toHydra = edge(usdt, hydraDot).routeId()
        val fromHydra = edge(hydraDot, usdt).routeId()
        val invalidRoutes = listOf(
            emptyList(),
            listOf(fromHydra),
            listOf(edge(dot, hydraDot).routeId()),
            listOf(direct, toHydra, fromHydra),
        )

        for (route in invalidRoutes) {
            val failure = runCatching { RouteScope.Selected(route).requireValidFor(dot, usdt) }.exceptionOrNull()
            assertTrue("Expected rejection for $route", failure is IllegalArgumentException)
        }
    }

    @Test
    fun `saved route waits for its exact exchange and restores steps in order`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val viaHub = edge(hydraDot, dot)
        val alternative = edge(dot, tao)
        val provider = edge(dot, tao, exchangeType = SwapExchangeType.EXCHANGER_A)
        val route = listOf(viaHub.routeId(), provider.routeId())
        val response = CompletableDeferred<List<SwapGraphEdge>>()
        val catalogues = combineSwapDirections(listOf(flowOf(listOf(alternative, viaHub))), loadExternalDirections { response.await() })

        val restored = async { catalogues.mapNotNull { it.resolveRouteOrNull(route) }.first() }
        val selected = async { catalogues.mapNotNull { it.graphForSelectedRouteOrNull(route) }.first() }
        runCurrent()
        assertFalse(restored.isCompleted)
        assertFalse(selected.isCompleted)

        response.complete(listOf(provider))
        assertEquals(listOf(viaHub, provider), restored.await())
        val graph = selected.await()
        val selectedRoute = RouteScope.Selected(route)
        val allowed = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }.forRoutes(selectedRoute)
        assertEquals(listOf(listOf(viaHub, provider)), graph.findDijkstraPathsBetween(hydraDot, tao, 2, allowed))
        val blockedAccount = EdgeVisitFilter<SwapGraphEdge> { _, previous -> previous == null }.forRoutes(selectedRoute)
        assertTrue(graph.findDijkstraPathsBetween(hydraDot, tao, 2, blockedAccount).isEmpty())
    }

    @Test
    fun `saved on-chain route resolves even while the external catalogue is pending or offline`() = runTest {
        val onChain = edge(hydraDot, dot)
        val directions = listOf(flowOf(listOf(onChain)))
        val route = listOf(onChain.routeId())
        val loading = combineSwapDirections(directions, loadExternalDirections { CompletableDeferred<List<SwapGraphEdge>>().await() }).first()
        val offline = IOException("offline")
        val failed = combineSwapDirections(directions, loadExternalDirections { throw offline }).first()

        assertEquals(listOf(onChain), loading.resolveRouteOrNull(route))
        assertEquals(listOf(onChain), failed.resolveRouteOrNull(route))
        val missing = listOf(route.single().copy(exchangeType = SwapExchangeType.EXCHANGER_A))
        assertSame(offline, runCatching { failed.resolveRouteOrNull(missing) }.exceptionOrNull())
    }

    @Test
    fun `saved pool is never substituted by a parallel pool or an ambiguous edge`() = runTest {
        val first = edge(dot, usdt)
        val second = edge(dot, usdt)
        `when`(first.poolId).thenReturn(SwapPoolId(dot.chainId, "first"))
        `when`(second.poolId).thenReturn(SwapPoolId(dot.chainId, "second"))
        val catalogue = combineSwapDirections(listOf(flowOf(listOf(first, second)))).first()
        val route = listOf(second.routeId())

        assertEquals(listOf(second), catalogue.resolveRouteOrNull(route))
        val missing = listOf(route.single().copy(pool = "gone"))
        assertTrue(runCatching { catalogue.resolveRouteOrNull(missing) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { catalogue.graphForSelectedRouteOrNull(missing) }.isFailure)

        val duplicate = combineSwapDirections(listOf(flowOf(listOf(second, second)))).first()
        assertTrue(runCatching { duplicate.resolveRouteOrNull(route) }.isFailure)
    }

    @Test
    fun `catalogue failure preserves on-chain tokens and is retryable for TAO`() = runTest {
        val xcm = edge(hydraDot, dot)
        val provider = edge(dot, usdt)
        val offline = IOException("offline")
        var requests = 0
        val catalogue = combineSwapDirections(
            listOf(flowOf(listOf(xcm))),
            loadExternalDirections {
                if (++requests < 3) throw offline
                listOf(provider)
            }
        )
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        assertEquals(setOf(dot), catalogue.readyForPair(hydraDot, dot, filter).first().graph.findAllPossibleDestinations(hydraDot))
        val error = runCatching { catalogue.readyForPair(dot, usdt, filter).first() }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(offline.message, error?.message)
        assertEquals(setOf(dot, usdt), catalogue.readyForPair(dot, usdt, filter).first().graph.findAllPossibleDestinations(hydraDot))
    }

    @Test
    fun `late refusal updates the picker and removes all routes through that exchange`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val access = MutableStateFlow(SwapRestrictionKind.NONE)
        val provider = edge(dot, tao, access)
        val otherPair = edge(usdt, tao, access)
        val onChain = edge(hydraDot, dot)
        val catalogues = combineSwapDirections(listOf(flowOf(listOf(onChain, provider, otherPair))))
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val observed = mutableListOf<SwapRouteCatalogue>()
        val collection = backgroundScope.launch { catalogues.toList(observed) }
        runCurrent()
        assertEquals(setOf(dot, tao), observed.single().graph.findAllPossibleDestinations(hydraDot))

        access.value = SwapRestrictionKind.REGION
        runCurrent()
        val blocked = observed.last()
        assertEquals(setOf(dot), blocked.graph.findAllPossibleDestinations(hydraDot))
        assertEquals(listOf(onChain, provider), blocked.resolveRouteOrNull(listOf(onChain.routeId(), provider.routeId())))
        val routeResult = runCatching { blocked.graphForSelectedRouteOrNull(listOf(onChain.routeId(), provider.routeId())) }
        assertTrue(routeResult.exceptionOrNull() is SwapRegionUnavailableException)
        assertEquals(setOf(tao), blocked.selectionAvailability(null, false) { filter }.regionRestricted)
        assertTrue(runCatching { blocked.graphForPair(hydraDot, tao, filter) }.exceptionOrNull() is SwapRegionUnavailableException)
        assertTrue(runCatching { blocked.graphForPair(usdt, tao, filter) }.exceptionOrNull() is SwapRegionUnavailableException)
        collection.cancelAndJoin()
    }

    @Test
    fun `already loaded on-chain and external routes compete in the same graph`() = runTest {
        val onChain = mock(OnChainSwapEdge::class.java)
        `when`(onChain.from).thenReturn(dot)
        `when`(onChain.to).thenReturn(usdt)
        `when`(onChain.restrictionKind).thenReturn(MutableStateFlow(SwapRestrictionKind.NONE))
        val external = edge(dot, usdt)
        val catalogue = combineSwapDirections(listOf(flowOf(listOf(onChain))), loadExternalDirections { listOf(external) })
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val graph = catalogue.readyForPair(dot, usdt, filter).first().graph
        val allRoutes = graph.findDijkstraPathsBetween(dot, usdt, 2, filter.forRoutes(RouteScope.All))
        assertEquals(setOf(listOf(onChain), listOf(external)), allRoutes.toSet())
        val onChainHostRoutes = graph.findDijkstraPathsBetween(dot, usdt, 2, filter.forRoutes(RouteScope.OnChain))
        assertEquals(listOf(listOf(onChain)), onChainHostRoutes)
    }

    @Test
    fun `only assets exclusive to a restricted exchange are unavailable for the selected side`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val restricted = MutableStateFlow(SwapRestrictionKind.REGION)
        val edges = listOf(edge(hydraDot, dot), edge(hydraDot, tao, restricted), edge(usdt, dot, restricted))
        val catalogue = combineSwapDirections(listOf(flowOf(edges))).first()
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val pay = catalogue.selectionAvailability(dot, selectingPay = true) { filter }
        assertEquals(setOf(hydraDot), pay.available)
        assertEquals(setOf(hydraDot), pay.compatible)
        assertEquals(setOf(usdt), pay.regionRestricted)
        val receive = catalogue.selectionAvailability(hydraDot, selectingPay = false) { filter }
        assertEquals(setOf(dot), receive.available)
        assertEquals(setOf(dot), receive.compatible)
        assertEquals(setOf(tao), receive.regionRestricted)
    }

    private fun edge(
        from: FullChainAssetId,
        to: FullChainAssetId,
        access: MutableStateFlow<SwapRestrictionKind> = MutableStateFlow(SwapRestrictionKind.NONE),
        exchangeType: SwapExchangeType = SwapExchangeType.HYDRATION
    ): SwapGraphEdge {
        return mock(SwapGraphEdge::class.java).also {
            `when`(it.from).thenReturn(from)
            `when`(it.to).thenReturn(to)
            `when`(it.exchangeType).thenReturn(exchangeType)
            `when`(it.restrictionKind).thenReturn(access)
        }
    }
}
