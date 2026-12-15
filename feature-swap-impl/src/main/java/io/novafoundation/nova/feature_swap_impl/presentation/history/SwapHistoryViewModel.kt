package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.domain.mapLoading
import io.novafoundation.nova.common.list.toListWithHeaders
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryViewModel internal constructor(
    selectedAccountUseCase: SelectedAccountUseCase,
    private val router: SwapRouter,
    retryMixinFactory: RetryMixin.Factory,
    historyInteractor: SwapHistoryInteractor,
    chainRegistry: ChainRegistry,
    private val historyFormatter: SwapHistoryFormatter,
) : BaseViewModel(), Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap history",
        onCancel = ::backClicked,
    )

    private val statusFilter = MutableStateFlow(SwapHistoryStatusFilter.ALL)

    private val routeFilter = MutableStateFlow(SwapHistoryRouteFilter.ALL)

    val selectedStatusFilter = statusFilter.asStateFlow()

    val selectedRouteFilter = routeFilter.asStateFlow()

    override val retryEvent = retryMixin.retryEvent

    internal val history = selectedAccountUseCase.selectedMetaAccountFlow()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { account ->
            retryMixin.observe(
                source = {
                    combine(
                        historyInteractor.observeHistory(account.id),
                        chainRegistry.chainsById,
                        statusFilter,
                        routeFilter,
                    ) { records, chains, status, route ->
                        records.filter { status.matches(it) && route.matches(it) }
                            .map { historyFormatter.format(it, chains) }
                    }.inBackground()
                },
                transform = { it.withSafeLoading() },
            )
        }.shareWhileSubscribed()

    internal val groupedHistory = history.mapLoading { historyFormatter.group(it).toListWithHeaders() }

    fun statusFilterChanged(filter: SwapHistoryStatusFilter) {
        statusFilter.value = filter
    }

    fun routeFilterChanged(filter: SwapHistoryRouteFilter) {
        routeFilter.value = filter
    }

    internal fun operationClicked(item: SwapHistoryItemModel) {
        router.openSwapHistoryDetails(item.id)
    }

    fun backClicked() {
        router.back()
    }
}
