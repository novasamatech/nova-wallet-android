package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import kotlinx.coroutines.flow.flatMapLatest
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.common.utils.graph.findAllPossibleDestinations
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAssetRole
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapSelectionAvailability
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.common.utils.combine
import io.novafoundation.nova.common.utils.graph.Graph
import io.novafoundation.nova.common.utils.graph.create
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraph
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow

internal class SwapRouteCatalogue(
    val graph: SwapGraph,
    private val restricted: List<SwapGraphEdge>,
    val external: ExtendedLoadingState<List<SwapGraphEdge>>
) {
    suspend fun graphForPair(pay: FullChainAssetId, receive: FullChainAssetId, filter: EdgeVisitFilter<SwapGraphEdge>): SwapGraph {
        if (restricted.any { it.to == receive }) {
            val reachable = graph.findAllPossibleDestinations(pay, filter)
            if (receive !in reachable && restricted.any { it.to == receive && (it.from == pay || it.from in reachable) }) {
                throw SwapRegionUnavailableException()
            }
        }
        return graph
    }

    suspend fun selectionAvailability(
        opposite: FullChainAssetId?,
        selectingPay: Boolean,
        filter: suspend () -> EdgeVisitFilter<SwapGraphEdge>
    ): SwapSelectionAvailability {
        val role = if (selectingPay) SwapAssetRole.PAY else SwapAssetRole.RECEIVE
        val available = graph.assetsForRole(role)
        val compatible = opposite?.let { graph.assetsForSelection(it, selectingPay, filter()) }.orEmpty()
        val restrictedAssets = restricted.mapTo(mutableSetOf()) { if (selectingPay) it.from else it.to }
        return SwapSelectionAvailability(available, compatible, restrictedAssets - available)
    }
}

internal inline fun <reified E : SwapGraphEdge> EdgeVisitFilter<SwapGraphEdge>.forEdgeType(): EdgeVisitFilter<SwapGraphEdge> =
    EdgeVisitFilter { edge, previous -> edge is E && shouldVisit(edge, previous) }

internal fun Flow<SwapRouteCatalogue>.readyForPair(
    pay: FullChainAssetId,
    receive: FullChainAssetId,
    filter: EdgeVisitFilter<SwapGraphEdge>
): Flow<SwapRouteCatalogue> = filter { catalogue ->
    when (val external = catalogue.external) {
        is ExtendedLoadingState.Loaded -> true
        ExtendedLoadingState.Loading -> receive in catalogue.graph.findAllPossibleDestinations(pay, filter)
        is ExtendedLoadingState.Error -> {
            if (receive !in catalogue.graph.findAllPossibleDestinations(pay, filter)) throw external.exception
            true
        }
    }
}

internal fun loadExternalDirections(load: suspend () -> List<SwapGraphEdge>): Flow<ExtendedLoadingState<List<SwapGraphEdge>>> = flow {
    coroutineScope {
        // A cache hit contributes its edges to the first graph. A slow provider can join later.
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            try {
                ExtendedLoadingState.Loaded(load())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ExtendedLoadingState.Error(failure)
            }
        }
        if (!request.isCompleted) emit(ExtendedLoadingState.Loading)
        emit(request.await())
    }
}

internal fun combineSwapDirections(
    directionsByExchange: List<Flow<List<SwapGraphEdge>>>,
    externalDirections: Flow<ExtendedLoadingState<List<SwapGraphEdge>>> = flowOf(ExtendedLoadingState.Loaded(emptyList()))
): Flow<SwapRouteCatalogue> {
    val onChain = if (directionsByExchange.isEmpty()) flowOf(emptyList()) else directionsByExchange.combine()
    return combine(onChain, externalDirections) { directions, external -> directions.flatten() + external.dataOrNull.orEmpty() to external }
        .flatMapLatest { (edges, external) ->
            val groups = edges.groupBy { it.restrictionKind }
            if (groups.isEmpty()) return@flatMapLatest flowOf(SwapRouteCatalogue(Graph.create(emptyList<SwapGraphEdge>()), emptyList(), external))

            combine(groups.keys) { kinds ->
                val available = mutableListOf<SwapGraphEdge>()
                val restricted = mutableListOf<SwapGraphEdge>()
                groups.values.forEachIndexed { index, edges ->
                    when (kinds[index]) {
                        SwapRestrictionKind.NONE -> available.addAll(edges)
                        SwapRestrictionKind.REGION -> restricted.addAll(edges)
                    }
                }
                SwapRouteCatalogue(Graph.create(available), restricted, external)
            }
        }
}
