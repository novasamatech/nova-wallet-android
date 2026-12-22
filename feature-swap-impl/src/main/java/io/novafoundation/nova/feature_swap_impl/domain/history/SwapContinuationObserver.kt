package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapContinuationIndicator
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

@OptIn(ExperimentalCoroutinesApi::class)
class SwapContinuationObserver @Inject constructor(
    private val selectedAccountUseCase: SelectedAccountUseCase,
    private val historyInteractor: SwapHistoryInteractor,
) : SwapContinuationIndicator {

    override fun hasResumableSwap(): Flow<Boolean> = observeLatest(historyInteractor::trackUnseenActiveExchanges)
        .map { it != null }
        .distinctUntilChanged()

    fun latest(): Flow<SwapHistoryRecord?> = observeLatest(historyInteractor::observeActiveExchanges)

    private fun observeLatest(source: (Long) -> Flow<List<SwapHistoryRecord>>): Flow<SwapHistoryRecord?> =
        selectedAccountUseCase.selectedMetaAccountFlow()
            .distinctUntilChangedBy { it.id }
            .flatMapLatest { account ->
                source(account.id)
                    .map { it.latestResumableSwap() }
                    .onStart { emit(null) }
            }
            .distinctUntilChanged()
            .inBackground()
}

internal fun List<SwapHistoryRecord>.latestResumableSwap(): SwapHistoryRecord? = asSequence()
    .filter { it.continuation is SwapContinuation.Available }
    .maxByOrNull { it.createdAt ?: Long.MIN_VALUE }
