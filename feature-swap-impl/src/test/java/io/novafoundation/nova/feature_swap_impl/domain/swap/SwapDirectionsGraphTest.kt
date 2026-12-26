package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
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

    private val allowAll = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }

    @Test
    fun `picker and quote use Asset Hub without waiting for Hydration or visiting its XCM edges`() = runTest {
        val hub = edge(dot, usdt, exchangeType = SwapExchangeType.ASSET_CONVERSION)
        val xcm = edge(dot, hydraDot, exchangeType = SwapExchangeType.CROSS_CHAIN)
        val hydration = CompletableDeferred<List<SwapGraphEdge>>()
        val catalogues = combineSwapDirections(
            listOf(
                loadSwapDirections(hydraDot.chainId) { hydration.await() },
                loadSwapDirections(dot.chainId) { listOf(hub) },
                directions(xcm)
            )
        )
        val filter = EdgeVisitFilter<SwapGraphEdge> { edge, _ ->
            check(edge.to != hydraDot)
            true
        }

        val observed = mutableListOf<SwapRouteCatalogue>()
        val collection = backgroundScope.launch { catalogues.toList(observed) }
        runCurrent()
        val partial = observed.single()
        val picker = partial.selectionAvailability(dot, selectingPay = false) { filter }
        assertEquals(setOf(usdt), picker.available)
        assertEquals(setOf(usdt), picker.compatible)
        val graph = catalogues.graphsForPair(dot, usdt, filter).first()
        assertEquals(listOf(listOf(hub)), graph.findDijkstraPathsBetween(dot, usdt, 10, filter))
        assertEquals(listOf(hub), partial.resolveRouteOrNull(listOf(hub.routeId())))
        assertEquals(0L, testScheduler.currentTime)

        hydration.complete(emptyList())
        runCurrent()
        assertEquals(setOf(usdt, hydraDot), observed.last().graph.findAllPossibleDestinations(dot))
        collection.cancelAndJoin()
    }

    @Test
    fun `the same picker recovers a network when its runtime sync finishes after the initial timeout`() = runTest {
        val hydration = CompletableDeferred<List<SwapGraphEdge>>()
        val hub = edge(dot, usdt)
        val transfer = edge(dot, hydraDot, exchangeType = SwapExchangeType.CROSS_CHAIN)
        val catalogues = combineSwapDirections(listOf(directions(hub, transfer), loadSwapDirections(hydraDot.chainId) { hydration.await() }))
        val observed = mutableListOf<SwapRouteCatalogue>()
        val collection = backgroundScope.launch { catalogues.toList(observed) }

        advanceTimeBy(16_000)
        assertTrue(observed.last().readiness is ExtendedLoadingState.Error)
        assertEquals(setOf(usdt), observed.last().selectionAvailability(dot, selectingPay = false) { allowAll }.available)

        hydration.complete(listOf(edge(hydraDot, dot)))
        runCurrent()
        assertTrue(observed.last().readiness is ExtendedLoadingState.Loaded)
        assertEquals(setOf(usdt, hydraDot), observed.last().selectionAvailability(dot, selectingPay = false) { allowAll }.compatible)
        collection.cancelAndJoin()
    }

    @Test
    fun `a regional restriction takes precedence over unrelated loading and failure but not a working route`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val restricted = edge(usdt, tao, MutableStateFlow(SwapRestrictionKind.REGION))
        val hub = edge(dot, usdt)
        val unrelated = listOf(loadSwapDirections { awaitCancellation() }, loadSwapDirections { throw IOException("offline") })

        for (other in unrelated) {
            val blocked = combineSwapDirections(listOf(directions(hub, restricted), other))
            val result = runCatching { blocked.graphsForPair(dot, tao, allowAll).first() }
            assertTrue(result.exceptionOrNull() is SwapRegionUnavailableException)

            val alternative = edge(dot, tao)
            val working = combineSwapDirections(listOf(directions(hub, restricted, alternative), other))
            val graph = working.graphsForPair(dot, tao, allowAll).first()
            assertEquals(listOf(listOf(alternative)), graph.findDijkstraPathsBetween(dot, tao, 1))
        }
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a partial graph waits for the missing pair and the exact saved step`() = runTest {
        val crossChain = edge(dot, hydraDot)
        val assetHub = edge(dot, usdt)
        val assetHubLoaded = CompletableDeferred<List<SwapGraphEdge>>()
        val catalogue = combineSwapDirections(listOf(directions(crossChain), loadSwapDirections { assetHubLoaded.await() }))
        val route = listOf(assetHub.routeId())

        val graph = async { catalogue.graphsForPair(dot, usdt, allowAll).first() }
        val restored = async { catalogue.mapNotNull { it.resolveRouteOrNull(route) }.first() }
        runCurrent()
        assertFalse(graph.isCompleted)
        assertFalse(restored.isCompleted)

        assetHubLoaded.complete(listOf(assetHub))
        assertEquals(listOf(listOf(assetHub)), graph.await().findDijkstraPathsBetween(dot, usdt, limit = 10))
        assertEquals(2, graph.await().numberOfEdges())
        assertEquals(listOf(assetHub), restored.await())
    }

    @Test
    fun `exchange failure keeps working pairs available and does not claim a missing path is final`() = runTest {
        val hub = edge(dot, usdt)
        val offline = IOException("offline")
        val catalogue = combineSwapDirections(listOf(directions(hub), loadSwapDirections { throw offline }))

        val available = catalogue.graphsForPair(dot, usdt, allowAll).first()
        assertEquals(setOf(usdt), available.findAllPossibleDestinations(dot))
        assertEquals(setOf(usdt), catalogue.first().selectionAvailability(dot, selectingPay = false) { allowAll }.compatible)
        val failure = runCatching { catalogue.graphsForPair(dot, hydraDot, allowAll).first() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(generateSequence(failure) { it.cause }.any { it === offline })
    }

    @Test
    fun `a stalled catalogue leaves loading and can be retried`() = runTest {
        var online = false
        val hub = edge(dot, usdt)
        val catalogue = combineSwapDirections(
            listOf(
                loadSwapDirections {
                    if (!online) awaitCancellation()
                    listOf(hub)
                }
            )
        )
        val result = async { runCatching { catalogue.first().selectionAvailability(dot, selectingPay = false) { allowAll } } }
        runCurrent()
        assertFalse(result.isCompleted)
        advanceTimeBy(30_000)
        assertTrue(result.isCompleted)
        assertTrue(result.await().exceptionOrNull() is IOException)

        online = true
        val picker = catalogue.first().selectionAvailability(dot, selectingPay = false) { allowAll }
        assertEquals(setOf(usdt), picker.compatible)
    }

    @Test
    fun `loaded empty exchanges produce an empty graph rather than leaving the quote loading`() = runTest {
        val graph = combineSwapDirections(listOf(directions(), directions())).graphsForPair(dot, usdt, allowAll).first()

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
        val pending = loadSwapDirections {
            started.complete(Unit)
            try {
                awaitCancellation()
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
        val graph = combineSwapDirections(listOf(directions(xcm, provider, afterTao))).first().graph

        val releaseGraph = combineSwapDirections(listOf(directions(xcm, provider))).first().graph
        assertEquals(setOf(hydraDot, dot), releaseGraph.assetsForRole(SwapAssetRole.PAY))
        assertEquals(setOf(dot, tao), releaseGraph.assetsForRole(SwapAssetRole.RECEIVE))
        assertEquals(listOf(listOf(provider)), graph.findDijkstraPathsBetween(dot, tao, 1))
        assertEquals(listOf(listOf(xcm, provider)), graph.findDijkstraPathsBetween(hydraDot, tao, 1))
        assertTrue(graph.findDijkstraPathsBetween(hydraDot, usdt, 1).isEmpty())
        assertEquals(setOf(dot, tao), graph.findAllPossibleDestinations(hydraDot))

        val regular = edge(dot, tao)
        val parallel = combineSwapDirections(listOf(directions(xcm, provider, regular, afterTao))).first().graph
        assertTrue(usdt in parallel.findAllPossibleDestinations(hydraDot))
        assertEquals(listOf(listOf(xcm, regular, afterTao)), parallel.findDijkstraPathsBetween(hydraDot, usdt, 1))
    }

    @Test
    fun `a delayed signer can use on-chain routes but never an external deposit`() {
        val external = edge(dot, usdt, exchangeType = SwapExchangeType.EXCHANGER_A)
        val onChain = mock(OnChainSwapEdge::class.java)

        assertTrue(onChain.canExecuteWith(CallExecutionType.DELAYED))
        assertFalse(external.canExecuteWith(CallExecutionType.DELAYED))
        assertTrue(external.canExecuteWith(CallExecutionType.IMMEDIATE))
    }

    @Test
    fun `picker can use on-chain directions while a TAO quote awaits the provider`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val xcm = edge(hydraDot, dot)
        val provider = edge(dot, tao)
        val response = CompletableDeferred<List<SwapGraphEdge>>()
        val graph = combineSwapDirections(listOf(directions(xcm), loadSwapDirections { response.await() }))
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        assertEquals(listOf(listOf(xcm)), graph.first().graph.findDijkstraPathsBetween(hydraDot, dot, 1))
        assertEquals(setOf(dot), graph.graphsForPair(hydraDot, dot, filter).first().findAllPossibleDestinations(hydraDot))
        val pending = async { graph.graphsForPair(hydraDot, tao, filter).first() }
        runCurrent()
        assertFalse(pending.isCompleted)
        response.complete(listOf(provider))
        assertEquals(listOf(listOf(xcm, provider)), pending.await().findDijkstraPathsBetween(hydraDot, tao, 1))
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
        val catalogues = combineSwapDirections(listOf(directions(alternative, viaHub), loadSwapDirections { response.await() }))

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
        val directions = listOf(directions(onChain))
        val route = listOf(onChain.routeId())
        val loading = combineSwapDirections(directions + loadSwapDirections { CompletableDeferred<List<SwapGraphEdge>>().await() }).first()
        val offline = IOException("offline")
        val failed = combineSwapDirections(directions + loadSwapDirections { throw offline }).first()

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
        val catalogue = combineSwapDirections(listOf(directions(first, second))).first()
        val route = listOf(second.routeId())

        assertEquals(listOf(second), catalogue.resolveRouteOrNull(route))
        val missing = listOf(route.single().copy(pool = "gone"))
        assertTrue(runCatching { catalogue.resolveRouteOrNull(missing) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { catalogue.graphForSelectedRouteOrNull(missing) }.isFailure)

        val duplicate = combineSwapDirections(listOf(directions(second, second))).first()
        assertTrue(runCatching { duplicate.resolveRouteOrNull(route) }.isFailure)
    }

    @Test
    fun `catalogue failure preserves on-chain tokens and is retryable for TAO`() = runTest {
        val xcm = edge(hydraDot, dot)
        val provider = edge(dot, usdt)
        val offline = IOException("offline")
        var requests = 0
        val catalogue = combineSwapDirections(
            listOf(
                directions(xcm),
                loadSwapDirections {
                    if (++requests < 3) throw offline
                    listOf(provider)
                }
            )
        )
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        assertEquals(setOf(dot), catalogue.graphsForPair(hydraDot, dot, filter).first().findAllPossibleDestinations(hydraDot))
        val error = runCatching { catalogue.graphsForPair(dot, usdt, filter).first() }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(offline.message, error?.message)
        assertEquals(setOf(dot, usdt), catalogue.graphsForPair(dot, usdt, filter).first().findAllPossibleDestinations(hydraDot))
    }

    @Test
    fun `late refusal updates the picker and removes all routes through that exchange`() = runTest {
        val tao = FullChainAssetId("bittensor", 0)
        val access = MutableStateFlow(SwapRestrictionKind.NONE)
        val provider = edge(dot, tao, access)
        val otherPair = edge(usdt, tao, access)
        val onChain = edge(hydraDot, dot)
        val catalogues = combineSwapDirections(listOf(directions(onChain, provider, otherPair)))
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
        assertTrue(runCatching { flowOf(blocked).graphsForPair(hydraDot, tao, filter).first() }.exceptionOrNull() is SwapRegionUnavailableException)
        assertTrue(runCatching { flowOf(blocked).graphsForPair(usdt, tao, filter).first() }.exceptionOrNull() is SwapRegionUnavailableException)
        collection.cancelAndJoin()
    }

    @Test
    fun `already loaded on-chain and external routes compete in the same graph`() = runTest {
        val onChain = mock(OnChainSwapEdge::class.java)
        `when`(onChain.from).thenReturn(dot)
        `when`(onChain.to).thenReturn(usdt)
        `when`(onChain.restrictionKind).thenReturn(MutableStateFlow(SwapRestrictionKind.NONE))
        val external = edge(dot, usdt)
        val catalogue = combineSwapDirections(listOf(directions(onChain), directions(external)))
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val graph = catalogue.graphsForPair(dot, usdt, filter).first()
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
        val catalogue = combineSwapDirections(listOf(loadSwapDirections { edges })).first()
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

    private fun directions(vararg edges: SwapGraphEdge) = loadSwapDirections { edges.toList() }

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
