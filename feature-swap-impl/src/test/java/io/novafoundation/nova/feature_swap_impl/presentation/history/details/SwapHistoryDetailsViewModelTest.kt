package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import io.novafoundation.nova.test_shared.whenever
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryDetailsViewModelTest {

    private val router = mock(SwapRouter::class.java)

    private val externalActions = mock(ExternalActions.Presentation::class.java)

    private val copyValueMixin = mock(CopyValueMixin::class.java)

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val detailsProvider = mock(SwapHistoryDetailsProvider::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val payload = SwapHistoryDetailsPayload("swap")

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
    fun `details follow current account clear stale data and release observation when hidden`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val firstSource = MutableSharedFlow<SwapHistoryDetailsModel?>()
        val secondSource = MutableSharedFlow<SwapHistoryDetailsModel?>()
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(firstSource)
        whenever(detailsProvider.observeDetails(43, payload.swapId)).thenReturn(secondSource)
        val viewModel = viewModel()
        val states = Channel<ExtendedLoadingState<SwapHistoryDetailsModel?>>(Channel.UNLIMITED)
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect { states.send(it) } }
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstSource.subscriptionCount.first { it == 1 }
            val model = details()
            firstSource.emit(model)
            assertSame(model, (states.receive() as ExtendedLoadingState.Loaded).data)

            selectedAccount.value = secondAccount
            assertEquals(ExtendedLoadingState.Loading, states.receive())
            firstSource.subscriptionCount.first { it == 0 }
            secondSource.subscriptionCount.first { it == 1 }
            secondSource.emit(null)
            assertNull((states.receive() as ExtendedLoadingState.Loaded).data)
            screen.cancelAndJoin()
            secondSource.subscriptionCount.first { it == 0 }
            verifyNoInteractions(router, externalActions, copyValueMixin)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `failed read retries same swap and restored screen reads payload again`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val failure = flow<SwapHistoryDetailsModel?> { throw IOException("unavailable") }
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(failure, source)
        val viewModel = viewModel()
        val restoredViewModel = viewModel()
        try {
            mockStatic(Log::class.java).use {
                val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
                runCurrent()
                val retry = requireNotNull(viewModel.retryEvent.value).peekContent()
                retry.onRetry()
                source.subscriptionCount.first { it == 1 }
                verify(detailsProvider, times(2)).observeDetails(42, "swap")
                screen.cancelAndJoin()
                source.subscriptionCount.first { it == 0 }
                val restored = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restoredViewModel.details.collect() }
                source.subscriptionCount.first { it == 1 }
                verify(detailsProvider, times(3)).observeDetails(42, "swap")
                restored.cancelAndJoin()
                source.subscriptionCount.first { it == 0 }
                verifyNoInteractions(router, externalActions, copyValueMixin)
            }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            restoredViewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `actions preserve support copy and explorer values`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val viewModel = viewModel()
        val support = SwapHistoryDetailsModel.Support(R.string.swap_external_contact_support, "https://example.org/support")
        val chain = mock(Chain::class.java)
        val type = ExternalActions.Type.Extrinsic("private-hash")
        try {
            viewModel.supportClicked(support)
            viewModel.rowClicked(SwapHistoryDetailsModel.Action.Copy("private-order-id"))
            viewModel.rowClicked(SwapHistoryDetailsModel.Action.External(type, chain))
            runCurrent()
            verify(externalActions).showBrowser(support.url)
            verify(externalActions).showExternalActions(type, chain)
            verify(copyValueMixin).copyValue("private-order-id")
            viewModel.backClicked()
            verify(router).back()
            verifyNoInteractions(detailsProvider)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun details() = SwapHistoryDetailsModel("Pending", null, emptyList(), null, AmountModel("5 DOT", null), null)

    private fun viewModel() = SwapHistoryDetailsViewModel(
        router = router,
        externalActions = externalActions,
        copyValueMixin = copyValueMixin,
        payload = payload,
        selectedAccountUseCase = selectedAccountUseCase,
        detailsProvider = detailsProvider,
        retryMixinFactory = retryMixinFactory,
    )
}
