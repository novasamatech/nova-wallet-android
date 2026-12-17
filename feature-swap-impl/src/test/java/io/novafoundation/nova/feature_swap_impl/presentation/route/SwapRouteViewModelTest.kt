package io.novafoundation.nova.feature_swap_impl.presentation.route

import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdown
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdownProvider
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteContent
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapRouteViewModelTest {

    private val operationMapper = mock(SwapOperationPayloadMapper::class.java)

    private val formatter = mock(SwapRouteDetailsFormatter::class.java)

    private val historyProvider = mock(SwapHistoryBreakdownProvider::class.java)

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val router = mock(SwapRouter::class.java)

    private val appLinksProvider = mock(AppLinksProvider::class.java)

    private val firstAccount = mock(MetaAccount::class.java)

    private val secondAccount = mock(MetaAccount::class.java)

    private val selectedAccount = MutableStateFlow(firstAccount)

    @Before
    fun setup() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        whenever(firstAccount.id).thenReturn(42L)
        whenever(secondAccount.id).thenReturn(43L)
        whenever(selectedAccountUseCase.selectedMetaAccountFlow()).thenReturn(selectedAccount)
        whenever(resourceManager.getString(R.string.common_error_general_title)).thenReturn("Error")
        whenever(resourceManager.getString(R.string.common_undefined_error_message)).thenReturn("Please retry")
    }

    @After
    fun teardown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `history follows the selected account clears the old route and releases observations when hidden`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val firstSource = MutableSharedFlow<SwapHistoryBreakdown?>()
        val secondSource = MutableSharedFlow<SwapHistoryBreakdown?>()
        whenever(historyProvider.observe(42, "saved-swap")).thenReturn(firstSource)
        whenever(historyProvider.observe(43, "saved-swap")).thenReturn(secondSource)
        val viewModel = viewModel(SwapBreakdownPayload.History(swapId = "saved-swap"))
        val states = Channel<ExtendedLoadingState<SwapRouteContent>>(Channel.UNLIMITED)
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.swapRoute.collect { states.send(it) } }
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstSource.subscriptionCount.first { it == 1 }
            val row = mock(SwapRouteItemModel.Transfer::class.java)
            val firstRoute = SwapRouteContent(items = listOf(row), showProviderTerms = true)
            val breakdown = mock(SwapHistoryBreakdown::class.java)
            whenever(formatter.formatHistory(breakdown)).thenReturn(firstRoute)
            firstSource.emit(breakdown)
            assertSame(firstRoute, (states.receive() as ExtendedLoadingState.Loaded).data)

            selectedAccount.value = secondAccount
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstSource.subscriptionCount.first { it == 0 }
            secondSource.subscriptionCount.first { it == 1 }
            val missing = SwapRouteContent(items = emptyList(), showProviderTerms = false)
            whenever(formatter.formatHistory(null)).thenReturn(missing)
            secondSource.emit(null)
            assertSame(missing, (states.receive() as ExtendedLoadingState.Loaded).data)
            assertEquals(R.string.swap_history_order_missing, missing.description)

            screen.cancelAndJoin()
            secondSource.subscriptionCount.first { it == 0 }
            verifyNoInteractions(operationMapper, router)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `retry and restored history screen read the same saved swap without restoring a quote`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val failure = flow<SwapHistoryBreakdown?> { throw IOException("unavailable") }
        val content = SwapRouteContent(items = emptyList(), showProviderTerms = false)
        whenever(formatter.formatHistory(null)).thenReturn(content)
        val source = MutableStateFlow<SwapHistoryBreakdown?>(null)
        whenever(historyProvider.observe(42, "saved-swap")).thenReturn(failure, source)
        val payload = SwapBreakdownPayload.History(swapId = "saved-swap")
        val viewModel = viewModel(payload)
        val restoredViewModel = viewModel(payload)
        try {
            mockStatic(Log::class.java).use {
                val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.swapRoute.collect() }
                runCurrent()
                val retry = requireNotNull(viewModel.retryEvent.value).peekContent()
                retry.onRetry()
                source.subscriptionCount.first { it == 1 }
                verify(historyProvider, times(2)).observe(42, "saved-swap")

                screen.cancelAndJoin()
                source.subscriptionCount.first { it == 0 }
                val restored = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restoredViewModel.swapRoute.collect() }
                source.subscriptionCount.first { it == 1 }
                verify(historyProvider, times(3)).observe(42, "saved-swap")
                restored.cancelAndJoin()
                verifyNoInteractions(operationMapper, router)
            }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            restoredViewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `confirmation route restores its captured operation and uses its wallet for formatting`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val operation = mock(SwapOperationPayload::class.java)
        val state = mock(SwapState::class.java)
        val quote = mock(SwapQuote::class.java)
        val fee = mock(SwapFee::class.java)
        val row = mock(SwapRouteItemModel.Transfer::class.java)
        val items = listOf(row)
        whenever(operation.metaAccountId).thenReturn(7L)
        whenever(state.quote).thenReturn(quote)
        whenever(state.fee).thenReturn(fee)
        whenever(quote.hasExternalStep).thenReturn(true)
        whenever(formatter.format(fee = fee, metaAccountId = 7)).thenReturn(items)
        val viewModel = viewModel(SwapBreakdownPayload.Operation(operation = operation))
        whenever(operationMapper.fromPayload(operation, viewModel.viewModelScope)).thenReturn(state)
        try {
            val result = viewModel.swapRoute.first { it is ExtendedLoadingState.Loaded }
            val loaded = (result as ExtendedLoadingState.Loaded).data
            assertSame(items, loaded.items)
            assertSame(result, viewModel.swapRoute.first())
            assertEquals(true, loaded.showProviderTerms)
            verify(operationMapper).fromPayload(operation, viewModel.viewModelScope)
            verify(formatter).format(fee = fee, metaAccountId = 7)
            verifyNoInteractions(historyProvider, selectedAccountUseCase, router)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun viewModel(payload: SwapBreakdownPayload): SwapRouteViewModel {
        val breakdownLoader = SwapBreakdownLoader(
            payload = payload,
            operationMapper = operationMapper,
            historyProvider = historyProvider,
            selectedAccountUseCase = selectedAccountUseCase,
            retryMixinFactory = retryMixinFactory,
            router = router,
        )
        return SwapRouteViewModel(
            breakdownLoader = breakdownLoader,
            formatter = formatter,
            router = router,
            appLinksProvider = appLinksProvider,
        )
    }
}
