package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryViewModel internal constructor(
    selectedAccountUseCase: SelectedAccountUseCase,
    private val router: SwapRouter,
    retryMixinFactory: RetryMixin.Factory,
    interactor: SwapHistoryInteractor,
    chainRegistry: ChainRegistry,
    formatter: SwapHistoryFormatter,
) : BaseViewModel(), Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap history",
        onCancel = ::backClicked,
    )

    override val retryEvent = retryMixin.retryEvent

    internal val history = selectedAccountUseCase.selectedMetaAccountFlow()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { account ->
            retryMixin.observe(
                source = {
                    combine(
                        interactor.observeHistory(account.id),
                        chainRegistry.chainsById,
                    ) { entries, chains ->
                        entries.map { formatter.format(it, chains) }
                    }.inBackground()
                },
                transform = { it.withSafeLoading() },
            )
        }.shareWhileSubscribed()

    internal fun operationClicked(item: SwapHistoryItemModel) {
        router.openSwapHistoryDetails(item.id)
    }

    fun backClicked() {
        router.back()
    }
}
