package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapOnChainTracking
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy

class RealSwapOnChainTracking @Inject constructor(
    private val selectedAccountUseCase: SelectedAccountUseCase,
    private val historyInteractor: SwapHistoryInteractor,
) : SwapOnChainTracking {

    override suspend fun trackActiveSwaps() {
        selectedAccountUseCase.selectedMetaAccountFlow()
            .distinctUntilChangedBy { it.id }
            .collectLatest { historyInteractor.trackActiveSwaps(it.id) }
    }
}
