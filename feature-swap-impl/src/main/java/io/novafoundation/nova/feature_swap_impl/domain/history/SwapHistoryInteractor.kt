package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class SwapHistoryInteractor @Inject constructor(
    private val orderRepository: ExchangerAOrderRepository,
    private val executionTracker: ExternalSwapExecutionTracker,
) {

    fun hasActiveSwapFlow(metaAccountId: Long): Flow<Boolean> = orderRepository.observeHistory(metaAccountId)
        .map { entries -> entries.any { it.isActive } }
        .distinctUntilChanged()

    fun observeHistory(metaAccountId: Long): Flow<List<SwapHistoryEntry>> =
        executionTracker.trackWhileVisible(orderRepository.observeHistory(metaAccountId)) { entries ->
            entries.mapTo(mutableSetOf()) { entry ->
                OrderAttemptKey(entry.id.metaAccountId, OrderAttemptId.fromString(entry.id.operationId))
            }
        }
}
