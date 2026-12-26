package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryViewModelTest {

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val router = mock(SwapRouter::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val historyInteractor = mock(SwapHistoryInteractor::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val historyFormatter = mock(SwapHistoryFormatter::class.java)

    private val priceSource = mock(SwapHistoryPriceSource::class.java)

    @Test
    fun `switching the selected account clears old history and cancels its observation`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val firstAccount = mock(MetaAccount::class.java)
        val secondAccount = mock(MetaAccount::class.java)
        whenever(firstAccount.id).thenReturn(1L)
        whenever(secondAccount.id).thenReturn(2L)
        val selectedAccount = MutableStateFlow(firstAccount)
        val firstHistory = MutableSharedFlow<List<SwapHistoryRecord>>()
        val secondHistory = MutableSharedFlow<List<SwapHistoryRecord>>()
        val chains = MutableStateFlow<Map<String, Chain>>(emptyMap())
        val firstRecord: SwapHistoryRecord = mock(SwapHistoryRecord::class.java)
        val secondRecord: SwapHistoryRecord = mock(SwapHistoryRecord::class.java)
        val firstItem = SwapHistoryItemModel(
            id = SwapHistoryItemId(metaAccountId = 1L, swapId = "first"),
            title = "Swap",
            amountColor = R.color.text_primary,
            indicator = SwapHistoryItemModel.Indicator.PENDING,
            pair = "pair",
            amount = "1",
            status = "Pending",
            date = null,
        )
        val secondItem = SwapHistoryItemModel(
            id = SwapHistoryItemId(metaAccountId = 2L, swapId = "second"),
            title = "Swap",
            amountColor = R.color.text_positive,
            indicator = null,
            pair = "pair",
            amount = "+2",
            status = "Completed",
            date = null,
        )
        val communicator = mock(SwapHistoryFiltersCommunicator::class.java)
        val responses = MutableSharedFlow<SwapHistoryFiltersCommunicator.Response>()
        whenever(communicator.responseFlow).thenReturn(responses)
        whenever(firstRecord.status).thenReturn(SwapHistoryRecord.Status.PENDING)
        whenever(secondRecord.status).thenReturn(SwapHistoryRecord.Status.COMPLETED)
        whenever(selectedAccountUseCase.selectedMetaAccountFlow()).thenReturn(selectedAccount)
        whenever(historyInteractor.observeHistory(1L)).thenReturn(firstHistory)
        whenever(historyInteractor.observeHistory(2L)).thenReturn(secondHistory)
        whenever(chainRegistry.chainsById).thenReturn(chains)
        whenever(historyFormatter.format(eq(firstRecord), eq(emptyMap()), anyLong())).thenReturn(firstItem)
        whenever(historyFormatter.format(eq(secondRecord), eq(emptyMap()), anyLong())).thenReturn(secondItem)
        val day = SwapHistoryDay(startOfDay = null, label = "Unknown date")
        whenever(historyFormatter.group(listOf(firstItem))).thenReturn(mapOf(day to listOf(firstItem)))
        whenever(historyFormatter.group(listOf(secondItem))).thenReturn(mapOf(day to listOf(secondItem)))
        val viewModel = SwapHistoryViewModel(
            selectedAccountUseCase = selectedAccountUseCase,
            router = router,
            retryMixinFactory = retryMixinFactory,
            historyInteractor = historyInteractor,
            chainRegistry = chainRegistry,
            historyFormatter = historyFormatter,
            priceSource = priceSource,
            filtersCommunicator = communicator,
        )
        try {
            val states = Channel<ExtendedLoadingState<SwapHistoryViewModel.Content>>(Channel.UNLIMITED)
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.history.collect { states.send(it) }
            }
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstHistory.subscriptionCount.first { it == 1 }
            firstHistory.emit(listOf(firstRecord))
            assertEquals(listOf(day, firstItem), (states.receive() as ExtendedLoadingState.Loaded).data.items)

            verify(historyInteractor).markHistoryViewed(1L, listOf(firstRecord))
            viewModel.filtersClicked()
            verify(communicator).openRequest(SwapHistoryFiltersCommunicator.Request(filters = SwapHistoryFilters()))
            val completed = SwapHistoryFilters(statuses = setOf(SwapHistoryFilters.Status.COMPLETED))
            responses.emit(SwapHistoryFiltersCommunicator.Response(filters = completed))
            assertEquals(R.string.swap_history_filtered_empty, (states.receive() as ExtendedLoadingState.Loaded).data.emptyMessage)
            assertEquals(true, viewModel.isFiltered.first())

            selectedAccount.value = secondAccount
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            secondHistory.subscriptionCount.first { it == 1 }
            assertEquals(0, firstHistory.subscriptionCount.value)
            firstHistory.emit(listOf(firstRecord))
            secondHistory.emit(emptyList())
            assertEquals(R.string.swap_history_empty, (states.receive() as ExtendedLoadingState.Loaded).data.emptyMessage)
            secondHistory.emit(listOf(secondRecord))
            assertEquals(listOf(day, secondItem), (states.receive() as ExtendedLoadingState.Loaded).data.items)

            whenever(selectedAccountUseCase.getSelectedMetaAccount()).thenReturn(secondAccount)
            viewModel.operationClicked(firstItem)
            verifyNoInteractions(router)
            viewModel.operationClicked(secondItem)
            verify(router).openSwapHistoryDetails(secondItem.id)

            screen.cancelAndJoin()
            secondHistory.subscriptionCount.first { it == 0 }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
