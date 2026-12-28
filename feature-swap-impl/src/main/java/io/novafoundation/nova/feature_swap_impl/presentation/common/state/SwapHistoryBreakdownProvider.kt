package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.networkFeeRequests
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalCoroutinesApi::class)
internal class SwapHistoryBreakdownProvider @Inject constructor(
    private val historyInteractor: SwapHistoryInteractor,
    private val chainRegistry: ChainRegistry,
    private val priceSource: SwapHistoryPriceSource,
) {

    fun observe(metaAccountId: Long, swapId: String, firstStep: Int = 0, lastStep: Int? = null): Flow<SwapHistoryBreakdown?> {
        val records = historyInteractor.observeDetails(metaAccountId, swapId)
        return combine(records, chainRegistry.chainsById, ::Pair).flatMapLatest { (record, chains) ->
            if (record == null || firstStep !in record.steps.indices) return@flatMapLatest flowOf(null)
            val last = lastStep ?: record.steps.lastIndex
            if (last !in firstStep..record.steps.lastIndex) return@flatMapLatest flowOf(null)

            val requests = record.networkFeeRequests(chains)
            if (requests.isEmpty()) {
                return@flatMapLatest flowOf(SwapHistoryBreakdown(record = record, firstStep = firstStep, lastStep = last, chains = chains, prices = emptyMap()))
            }

            priceSource.observeResolved(requests).map { prices ->
                SwapHistoryBreakdown(record = record, firstStep = firstStep, lastStep = last, chains = chains, prices = prices)
            }
        }
    }
}
