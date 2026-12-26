package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAmountInputConstraints
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.AssetExchange
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import kotlinx.coroutines.flow.flatMapLatest
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.common.utils.graph.findAllPossibleDestinations
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAssetRole
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapSelectionAvailability
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.common.utils.combine
import io.novafoundation.nova.common.utils.graph.Graph
import io.novafoundation.nova.common.utils.graph.allEdges
import io.novafoundation.nova.common.utils.graph.create
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraph
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.asLoaded
import io.novafoundation.nova.common.domain.filterLoaded
import io.novafoundation.nova.common.domain.map
import io.novafoundation.nova.common.domain.onError
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.emptyFlow

internal class SwapRouteCatalogue(
    val graph: SwapGraph,
    private val restricted: List<SwapGraphEdge>,
    val readiness: ExtendedLoadingState<Unit>
) {
    fun resolveRouteOrNull(route: List<SwapRouteEdgeId>): List<SwapGraphEdge>? {
        // A saved route can still be displayed after a regional restriction takes effect.
        val edgesById = (graph.allEdges() + restricted).groupBy { it.routeId() }
        return route.map { id ->
            edgesById[id]?.single() ?: when (val state = readiness) {
                ExtendedLoadingState.Loading -> return null
                is ExtendedLoadingState.Error -> throw state.exception
                is ExtendedLoadingState.Loaded -> error("Saved swap step is unavailable: $id")
            }
        }
    }

    fun graphForSelectedRouteOrNull(route: List<SwapRouteEdgeId>): SwapGraph? {
        val edges = resolveRouteOrNull(route) ?: return null
        if (edges.any { it in restricted }) throw SwapRegionUnavailableException()
        return Graph.create(edges)
    }

    suspend fun graphForPair(
        pay: FullChainAssetId,
        receive: FullChainAssetId,
        filter: EdgeVisitFilter<SwapGraphEdge>
    ): ExtendedLoadingState<SwapGraph> {
        if (readiness is ExtendedLoadingState.Loaded && restricted.none { it.to == receive }) return graph.asLoaded()

        val reachable = graph.findAllPossibleDestinations(pay, filter)
        if (receive in reachable) return graph.asLoaded()
        if (restricted.any { it.to == receive && (it.from == pay || it.from in reachable) }) {
            return ExtendedLoadingState.Error(SwapRegionUnavailableException())
        }

        return readiness.map { graph }
    }

    suspend fun selectionAvailability(
        opposite: FullChainAssetId?,
        selectingPay: Boolean,
        filter: suspend () -> EdgeVisitFilter<SwapGraphEdge>
    ): SwapSelectionAvailability {
        if (graph.adjacencyList.isEmpty() && restricted.isEmpty() && readiness is ExtendedLoadingState.Error) {
            throw readiness.exception
        }

        val role = if (selectingPay) SwapAssetRole.PAY else SwapAssetRole.RECEIVE
        val available = graph.assetsForRole(role)
        val compatible = opposite?.let { graph.assetsForSelection(it, selectingPay, filter()) }.orEmpty()
        val restrictedAssets = restricted.mapTo(mutableSetOf()) { if (selectingPay) it.from else it.to }
        return SwapSelectionAvailability(available, compatible, restrictedAssets - available)
    }
}

internal sealed interface RouteScope {
    data object All : RouteScope
    data object OnChain : RouteScope
    data class Selected(val route: List<SwapRouteEdgeId>) : RouteScope {

        fun requireValidFor(pay: FullChainAssetId, receive: FullChainAssetId) {
            require(route.isNotEmpty()) { "Selected route is empty" }
            require(route.first().from == pay) { "Selected route must start with the pay asset" }
            require(route.last().to == receive) { "Selected route must end with the receive asset" }
            require(route.dropLast(1).none { it.to == receive }) { "Selected route reaches the receive asset before the final step" }
        }
    }
}

/** An external deposit must be sent at once. With a delayed signer the order can expire before the others approve. */
internal fun SwapGraphEdge.canExecuteWith(executionType: CallExecutionType): Boolean = when (executionType) {
    CallExecutionType.IMMEDIATE -> true
    CallExecutionType.DELAYED -> this is OnChainSwapEdge
}

internal fun EdgeVisitFilter<SwapGraphEdge>.forRoutes(scope: RouteScope): EdgeVisitFilter<SwapGraphEdge> = when (scope) {
    RouteScope.All -> this
    RouteScope.OnChain -> EdgeVisitFilter { edge, previous -> edge is OnChainSwapEdge && shouldVisit(edge, previous) }
    is RouteScope.Selected -> EdgeVisitFilter { edge, previous ->
        val index = scope.route.indexOf(edge.routeId())
        index >= 0 && scope.route.getOrNull(index - 1) == previous?.routeId() && shouldVisit(edge, previous)
    }
}

internal fun Flow<SwapRouteCatalogue>.graphsForPair(
    pay: FullChainAssetId,
    receive: FullChainAssetId,
    filter: EdgeVisitFilter<SwapGraphEdge>
): Flow<SwapGraph> = map { it.graphForPair(pay, receive, filter) }
    .onError { throw it }
    .filterLoaded()

internal fun combineSwapDirections(
    directionsByExchange: List<Flow<SwapExchangeDirections>>
): Flow<SwapRouteCatalogue> {
    val directions = if (directionsByExchange.isEmpty()) flowOf(emptyList()) else directionsByExchange.combine()
    return directions.flatMapLatest { exchanges ->
        val readiness = exchanges.readiness()
        val edges = exchanges.availableEdges()
        if (edges.isEmpty()) {
            if (readiness is ExtendedLoadingState.Loading) return@flatMapLatest emptyFlow()

            val graph = Graph.create(emptyList<SwapGraphEdge>())
            return@flatMapLatest flowOf(SwapRouteCatalogue(graph = graph, restricted = emptyList(), readiness = readiness))
        }

        val groups = edges.groupBy { it.restrictionKind }
        combine(groups.keys) { kinds ->
            val available = mutableListOf<SwapGraphEdge>()
            val restricted = mutableListOf<SwapGraphEdge>()
            groups.values.forEachIndexed { index, edges ->
                when (kinds[index]) {
                    SwapRestrictionKind.NONE -> available.addAll(edges)
                    SwapRestrictionKind.REGION -> restricted.addAll(edges)
                }
            }
            SwapRouteCatalogue(graph = Graph.create(available), restricted = restricted, readiness = readiness)
        }
    }
}

private fun List<SwapExchangeDirections>.readiness(): ExtendedLoadingState<Unit> {
    if (any { it.state is ExtendedLoadingState.Loading }) return ExtendedLoadingState.Loading

    val failure = firstNotNullOfOrNull { it.state as? ExtendedLoadingState.Error }
    return failure ?: ExtendedLoadingState.Loaded(Unit)
}

private fun List<SwapExchangeDirections>.availableEdges(): List<SwapGraphEdge> {
    // XCM config can arrive before a chain's pools. Traversing its transfer edges would still await that chain's runtime.
    val unavailableChains = mapNotNull { exchange -> exchange.chainId?.takeUnless { exchange.state is ExtendedLoadingState.Loaded } }
    return flatMap { it.state.dataOrNull.orEmpty() }.filterNot { edge ->
        edge.exchangeType == SwapExchangeType.CROSS_CHAIN && (edge.from.chainId in unavailableChains || edge.to.chainId in unavailableChains)
    }
}

internal suspend fun AssetExchange.External.inputConstraintsForPair(
    pay: Chain.Asset?,
    receive: Chain.Asset,
    graph: SwapGraph,
    filter: EdgeVisitFilter<SwapGraphEdge>,
): SwapAmountInputConstraints {
    val incoming = graph.allEdges().filter { it.exchangeType == exchangeType && it.to == receive.fullId }
    if (incoming.isEmpty()) return SwapAmountInputConstraints()
    if (pay == null) return SwapAmountInputConstraints(receive = amountInputConstraints(receive))

    // A stricter provider limit must not prevent the first quote for an on-chain alternative.
    val onChain = graph.findAllPossibleDestinations(pay.fullId, filter.forRoutes(RouteScope.OnChain))
    if (receive.fullId in onChain) return SwapAmountInputConstraints()

    val payLimit = when {
        incoming.any { it.from == pay.fullId } -> amountInputConstraints(pay)
        incoming.any { it.from in onChain } -> DecimalInputConstraints.FractionOnly(pay.precision.value)
        else -> return SwapAmountInputConstraints()
    }
    return SwapAmountInputConstraints(pay = payLimit, receive = amountInputConstraints(receive))
}

internal fun SwapAmountInputConstraints.forQuotedRoute(quote: SwapQuote?): SwapAmountInputConstraints {
    if (quote == null) return this
    if (!quote.hasExternalStep) return SwapAmountInputConstraints()

    val first = quote.quotedPath.path.first().edge
    return if (first is OnChainSwapEdge) copy(pay = DecimalInputConstraints.FractionOnly(quote.assetIn.precision.value)) else this
}
