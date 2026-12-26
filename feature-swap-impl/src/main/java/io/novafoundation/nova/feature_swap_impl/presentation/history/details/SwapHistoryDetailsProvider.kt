package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

@OptIn(ExperimentalCoroutinesApi::class)
internal class SwapHistoryDetailsProvider @Inject constructor(
    private val historyInteractor: SwapHistoryInteractor,
    private val detailsFormatter: SwapHistoryDetailsFormatter,
    private val chainRegistry: ChainRegistry,
    private val accountsFormatter: SwapHistoryAccountsFormatter,
    private val amountsFormatter: SwapHistoryAmountsFormatter,
    private val priceSource: SwapHistoryPriceSource,
) {

    fun observeDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryDetailsModel?> {
        val records = historyInteractor.observeHistoryDetails(metaAccountId, swapId)
        return combine(records, chainRegistry.chainsById, ::Pair).flatMapLatest { (record, chains) ->
            if (record == null) return@flatMapLatest flowOf(null)

            val accounts = accountsFormatter.format(record, chains)
            val requests = amountsFormatter.requests(record, chains)
            if (requests.isEmpty()) {
                return@flatMapLatest flowOf(detailsFormatter.format(record, chains, accounts, prices = emptyMap(), now = System.currentTimeMillis()))
            }

            priceSource.observe(requests)
                .onStart { emit(emptyMap()) }
                .distinctUntilChanged()
                .map { prices -> detailsFormatter.format(record, chains, accounts, prices, now = System.currentTimeMillis()) }
        }
    }
}
