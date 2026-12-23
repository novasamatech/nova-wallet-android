package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

private val DIRECTIONS_TIMEOUT = 15.seconds

internal class SwapExchangeDirections(
    val chainId: ChainId?,
    val state: ExtendedLoadingState<List<SwapGraphEdge>>
)

internal fun loadSwapDirections(
    chainId: ChainId? = null,
    load: suspend () -> List<SwapGraphEdge>
): Flow<SwapExchangeDirections> = flow {
    coroutineScope {
        // Include cache hits in the first catalogue. Only a suspended request needs a loading state.
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            runCatchingCancellable { load() }.fold(
                onSuccess = { ExtendedLoadingState.Loaded(it) },
                onFailure = { ExtendedLoadingState.Error(it) }
            )
        }

        if (!request.isCompleted) {
            emit(SwapExchangeDirections(chainId = chainId, state = ExtendedLoadingState.Loading))
            // Bound the initial wait. An open picker can still observe a late runtime sync until collection stops.
            if (withTimeoutOrNull(DIRECTIONS_TIMEOUT) { request.join() } == null) {
                val timeout = ExtendedLoadingState.Error(IOException("Swap directions timed out"))
                emit(SwapExchangeDirections(chainId = chainId, state = timeout))
            }
        }

        emit(SwapExchangeDirections(chainId = chainId, state = request.await()))
    }
}
