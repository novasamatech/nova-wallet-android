package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.lifecycle.viewModelScope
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
import org.mockito.Mockito.mock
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
        val firstRecord = mock(SwapHistoryRecord::class.java)
        val secondRecord = mock(SwapHistoryRecord::class.java)
        val firstItem = SwapHistoryItemModel(
            id = SwapHistoryItemId(metaAccountId = 1L, swapId = "first"),
            pair = "pair",
            amount = "1",
            status = "Pending",
            date = null,
        )
        val secondItem = SwapHistoryItemModel(
            id = SwapHistoryItemId(metaAccountId = 2L, swapId = "second"),
            pair = "pair",
            amount = "2",
            status = "Pending",
            date = null,
        )
        whenever(selectedAccountUseCase.selectedMetaAccountFlow()).thenReturn(selectedAccount)
        whenever(historyInteractor.observeHistory(1L)).thenReturn(firstHistory)
        whenever(historyInteractor.observeHistory(2L)).thenReturn(secondHistory)
        whenever(chainRegistry.chainsById).thenReturn(chains)
        whenever(historyFormatter.format(firstRecord, emptyMap())).thenReturn(firstItem)
        whenever(historyFormatter.format(secondRecord, emptyMap())).thenReturn(secondItem)
        val viewModel = SwapHistoryViewModel(
            selectedAccountUseCase = selectedAccountUseCase,
            router = router,
            retryMixinFactory = retryMixinFactory,
            historyInteractor = historyInteractor,
            chainRegistry = chainRegistry,
            historyFormatter = historyFormatter,
        )
        try {
            val states = Channel<ExtendedLoadingState<List<SwapHistoryItemModel>>>(Channel.UNLIMITED)
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.history.collect { states.send(it) }
            }
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstHistory.subscriptionCount.first { it == 1 }
            firstHistory.emit(listOf(firstRecord))
            assertEquals(listOf(firstItem), (states.receive() as ExtendedLoadingState.Loaded).data)

            selectedAccount.value = secondAccount
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            secondHistory.subscriptionCount.first { it == 1 }
            assertEquals(0, firstHistory.subscriptionCount.value)
            firstHistory.emit(listOf(firstRecord))
            secondHistory.emit(listOf(secondRecord))
            assertEquals(listOf(secondItem), (states.receive() as ExtendedLoadingState.Loaded).data)

            screen.cancelAndJoin()
            secondHistory.subscriptionCount.first { it == 0 }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
