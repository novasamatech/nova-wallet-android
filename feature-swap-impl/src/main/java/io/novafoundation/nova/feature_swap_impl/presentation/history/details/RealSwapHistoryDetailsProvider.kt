package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsProvider
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart

internal class RealSwapHistoryDetailsProvider @Inject constructor(
    private val executionTracker: ExternalSwapExecutionTracker,
    private val detailsFormatter: ExternalSwapDetailsFormatter,
    private val chainRegistry: ChainRegistry,
) : SwapHistoryDetailsProvider {

    override fun observeDetails(metaAccountId: Long, operationId: String): Flow<SwapHistoryDetailsModel?> {
        val key = OrderAttemptKey(metaAccountId, OrderAttemptId.fromString(operationId))
        return combine(
            executionTracker.observeVisible(key),
            chainRegistry.chainsById,
        ) { execution, chains ->
            execution?.let { detailsFormatter.format(it, chains) }
        }
    }
}
