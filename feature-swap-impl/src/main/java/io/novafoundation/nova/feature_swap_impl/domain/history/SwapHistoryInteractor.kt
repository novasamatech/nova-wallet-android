package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class SwapHistoryInteractor @Inject constructor(
    private val historyRepository: SwapHistoryRepository,
    private val executionTracker: ExternalSwapExecutionTracker,
) {

    fun hasActiveSwapFlow(metaAccountId: Long): Flow<Boolean> = historyRepository.observeHistory(metaAccountId)
        .map { snapshot -> snapshot.records.any { it.isActive } }
        .distinctUntilChanged()

    fun observeHistory(metaAccountId: Long): Flow<List<SwapHistoryRecord>> =
        // TODO(NW-2529): Reconcile saved on-chain attempts from finalized chain facts before enabling mixed-route resumption.
        // The current foreground tracker refreshes external orders; reading on-chain history never resubmits a saved attempt.
        executionTracker.trackWhileVisible(historyRepository.observeHistory(metaAccountId)) { snapshot ->
            snapshot.orderKeys
        }.map { it.records }
}
