package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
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
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryViewModelTest {

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val router = mock(SwapRouter::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val interactor = mock(SwapHistoryInteractor::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val formatter = mock(SwapHistoryFormatter::class.java)

    @Test
    fun `switching the selected account clears old history and cancels its observation`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val firstAccount = mock(MetaAccount::class.java)
        val secondAccount = mock(MetaAccount::class.java)
        `when`(firstAccount.id).thenReturn(1L)
        `when`(secondAccount.id).thenReturn(2L)
        val selectedAccount = MutableStateFlow(firstAccount)
        val firstHistory = MutableSharedFlow<List<SwapHistoryEntry>>()
        val secondHistory = MutableSharedFlow<List<SwapHistoryEntry>>()
        val chains = MutableStateFlow<Map<String, Chain>>(emptyMap())
        val firstEntry = mock(SwapHistoryEntry::class.java)
        val secondEntry = mock(SwapHistoryEntry::class.java)
        val firstItem = SwapHistoryItemModel(SwapHistoryItemId(1L, "first"), "pair", "1", "Pending", null)
        val secondItem = SwapHistoryItemModel(SwapHistoryItemId(2L, "second"), "pair", "2", "Pending", null)
        `when`(selectedAccountUseCase.selectedMetaAccountFlow()).thenReturn(selectedAccount)
        `when`(interactor.observeHistory(1L)).thenReturn(firstHistory)
        `when`(interactor.observeHistory(2L)).thenReturn(secondHistory)
        `when`(chainRegistry.chainsById).thenReturn(chains)
        `when`(formatter.format(firstEntry, emptyMap())).thenReturn(firstItem)
        `when`(formatter.format(secondEntry, emptyMap())).thenReturn(secondItem)
        val viewModel = SwapHistoryViewModel(selectedAccountUseCase, router, retryMixinFactory, interactor, chainRegistry, formatter)
        try {
            val states = Channel<ExtendedLoadingState<List<SwapHistoryItemModel>>>(Channel.UNLIMITED)
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.history.collect { states.send(it) }
            }
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstHistory.subscriptionCount.first { it == 1 }
            firstHistory.emit(listOf(firstEntry))
            assertEquals(listOf(firstItem), (states.receive() as ExtendedLoadingState.Loaded).data)

            selectedAccount.value = secondAccount
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            secondHistory.subscriptionCount.first { it == 1 }
            assertEquals(0, firstHistory.subscriptionCount.value)
            firstHistory.emit(listOf(firstEntry))
            secondHistory.emit(listOf(secondEntry))
            assertEquals(listOf(secondItem), (states.receive() as ExtendedLoadingState.Loaded).data)

            screen.cancelAndJoin()
            secondHistory.subscriptionCount.first { it == 0 }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
