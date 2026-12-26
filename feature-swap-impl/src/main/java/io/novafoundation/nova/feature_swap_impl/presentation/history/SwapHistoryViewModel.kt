package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.list.toListWithHeaders
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.openSwapHistoryDetailsIfWalletSelected
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryViewModel internal constructor(
    private val selectedAccountUseCase: SelectedAccountUseCase,
    private val router: SwapRouter,
    retryMixinFactory: RetryMixin.Factory,
    private val historyInteractor: SwapHistoryInteractor,
    chainRegistry: ChainRegistry,
    private val historyFormatter: SwapHistoryFormatter,
    private val priceSource: SwapHistoryPriceSource,
    private val filtersCommunicator: SwapHistoryFiltersCommunicator,
) : BaseViewModel(), Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap history",
        onCancel = ::backClicked,
    )

    private val filters = MutableStateFlow(SwapHistoryFilters())

    val isFiltered = filters.map { it.isFiltered }.distinctUntilChanged()

    override val retryEvent = retryMixin.retryEvent

    internal val history = selectedAccountUseCase.selectedMetaAccountFlow()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { account ->
            retryMixin.observe(
                source = {
                    combine(
                        historyInteractor.observeHistory(account.id),
                        chainRegistry.chainsById,
                        filters,
                    ) { records, chains, filters ->
                        content(records, chains, filters).onEach {
                            if (!filters.isFiltered) historyInteractor.markHistoryViewed(account.id, records)
                        }
                    }.flatMapLatest { it }.inBackground()
                },
                transform = { it.withSafeLoading() },
            )
        }

    init {
        filtersCommunicator.responseFlow.onEach { filters.value = it.filters }.launchIn(viewModelScope)
    }

    private fun content(
        records: List<SwapHistoryRecord>,
        chains: Map<ChainId, Chain>,
        filters: SwapHistoryFilters,
    ): Flow<Content> {
        val now = System.currentTimeMillis()
        val rows = records.filter(filters::matches).map { record ->
            Row(
                record = record,
                item = historyFormatter.format(record, chains, now),
                request = historyFormatter.priceRequest(record, chains),
            )
        }
        if (rows.isEmpty()) {
            val message = if (records.isEmpty()) R.string.swap_history_empty else R.string.swap_history_filtered_empty
            return flowOf(Content(items = emptyList(), emptyMessage = message))
        }

        return withPrices(rows).map { Content(items = historyFormatter.group(it).toListWithHeaders()) }
    }

    private fun withPrices(rows: List<Row>): Flow<List<SwapHistoryItemModel>> {
        val requests = rows.mapNotNull { it.request }
        if (requests.isEmpty()) return flowOf(rows.map { it.item })

        return priceSource.observe(requests)
            .onStart { emit(emptyMap()) }
            .distinctUntilChanged()
            .map { prices ->
                rows.map { row ->
                    val token = row.request?.let(prices::get)
                    if (token == null) row.item else historyFormatter.withFiat(row.item, row.record, token)
                }
            }
    }

    fun filtersClicked() {
        filtersCommunicator.openRequest(SwapHistoryFiltersCommunicator.Request(filters = filters.value))
    }

    internal fun operationClicked(item: SwapHistoryItemModel) = launchUnit {
        router.openSwapHistoryDetailsIfWalletSelected(item.id, selectedAccountUseCase.getSelectedMetaAccount().id)
    }

    fun backClicked() {
        router.back()
    }

    internal class Content(
        val items: List<Any>,
        @StringRes val emptyMessage: Int? = null,
    )

    private class Row(
        val record: SwapHistoryRecord,
        val item: SwapHistoryItemModel,
        val request: SwapHistoryPriceSource.Request?,
    )
}
