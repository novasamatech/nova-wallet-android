package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

internal class SwapHistoryDetailsProvider @Inject constructor(
    private val historyInteractor: SwapHistoryInteractor,
    private val detailsFormatter: SwapHistoryDetailsFormatter,
    private val chainRegistry: ChainRegistry,
) {

    fun observeDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryDetailsModel?> {
        val record = historyInteractor.observeDetails(metaAccountId, swapId)
        return combine(
            record,
            chainRegistry.chainsById
        ) { record, chains ->
            record?.let { detailsFormatter.format(it, chains) }
        }
    }
}
