package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.view.bottomSheet.description.RealDescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryDetailsViewModelTest {

    private val router = mock(SwapRouter::class.java)

    private val externalActions = mock(ExternalActions.Presentation::class.java)

    private val copyValueMixin = mock(CopyValueMixin::class.java)

    private val continuationLoader = mock(SwapContinuationLoader::class.java)

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val detailsProvider = mock(SwapHistoryDetailsProvider::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val descriptionBottomSheetLauncher = RealDescriptionBottomSheetLauncher()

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
            verifyNoInteractions(router, externalActions)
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
                verifyNoInteractions(router, externalActions)
            }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            restoredViewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `actions preserve support information and explorer values`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val viewModel = viewModel()
        val support = SwapHistoryDetailsModel.Support(
            label = R.string.swap_external_contact_support,
            url = "https://example.org/support",
        )
        val chain = mock(Chain::class.java)
        val type = ExternalActions.Type.Extrinsic("private-hash")
        try {
            viewModel.supportClicked(support)
            viewModel.rowClicked(SwapHistoryDetailsModel.Action.CopyExchangeId("order-id"))
            runCurrent()
            verify(copyValueMixin).copyValue("order-id")
            whenever(resourceManager.getString(R.string.common_transaction_id)).thenReturn("Transaction ID")
            viewModel.rowClicked(SwapHistoryDetailsModel.Action.External(type = type, chain = chain))
            runCurrent()
            viewModel.rowClicked(SwapHistoryDetailsModel.Action.Info(title = R.string.common_transaction_id, value = "private-hash"))
            runCurrent()
            verify(externalActions).showBrowser(support.url)
            verify(externalActions).showExternalActions(type, chain)
            assertEquals("private-hash", viewModel.showDescriptionEvent.value?.peekContent()?.description)
            viewModel.backClicked()
            verify(router).back()
            verifyNoInteractions(detailsProvider)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `continuation opens one confirmation and does not create or submit a swap`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val action = SwapHistoryDetailsModel.Button.Continue(SwapHistoryItemId(metaAccountId = 42, swapId = "swap"))
        val route = SwapBreakdownPayload.History(swapId = payload.swapId, firstStep = 0, lastStep = 0)
        val part = mock(SwapPartModel::class.java)
        whenever(part.breakdown).thenReturn(route)
        val model = detailsWithButton(action, parts = listOf(part))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(model)
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val viewModel = viewModel()
        val operation = mock(SwapOperationPayload::class.java)
        whenever(continuationLoader.load(action.id, viewModel)).thenAnswer {
            viewModel.partRouteClicked(route)
            operation
        }
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.actionClicked(action)
            viewModel.actionClicked(action)
            runCurrent()

            verify(continuationLoader, times(1)).load(action.id, viewModel)
            verify(router, times(1)).openSwapConfirmation(operation)
            assertEquals(false, viewModel.actionInProgress.value)
            viewModel.screenResumed()
            viewModel.actionClicked(action)
            runCurrent()
            verify(router, times(2)).openSwapConfirmation(operation)
            viewModel.backClicked()
            viewModel.partRouteClicked(route)
            verify(router, times(0)).openSwapRoute(route)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `account changed while continuation loads discards navigation and clears progress`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val action = SwapHistoryDetailsModel.Button.Continue(SwapHistoryItemId(metaAccountId = 42, swapId = "swap"))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(detailsWithButton(action))
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        whenever(detailsProvider.observeDetails(43, payload.swapId)).thenReturn(MutableStateFlow(null))
        val operation = mock(SwapOperationPayload::class.java)
        val viewModel = viewModel()
        whenever(continuationLoader.load(action.id, viewModel)).thenAnswer {
            selectedAccount.value = secondAccount
            Result.success(operation)
        }
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.actionClicked(action)
            runCurrent()

            verifyNoInteractions(router)
            assertEquals(false, viewModel.actionInProgress.value)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `saved operation becomes unavailable while continuation loads prevents navigation`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val action = SwapHistoryDetailsModel.Button.Continue(SwapHistoryItemId(metaAccountId = 42, swapId = "swap"))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(detailsWithButton(action))
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val operation = mock(SwapOperationPayload::class.java)
        val viewModel = viewModel()
        whenever(continuationLoader.load(action.id, viewModel)).thenAnswer {
            source.value = detailsWithButton(null)
            runCurrent()
            Result.success(operation)
        }
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.actionClicked(action)
            runCurrent()

            verifyNoInteractions(router)
            assertEquals(false, viewModel.actionInProgress.value)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `repeat starts separate settings flow and stale button cannot navigate`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repeat = mock(SwapSettingsPayload.RepeatOperation::class.java)
        val action = SwapHistoryDetailsModel.Button.Repeat(id = SwapHistoryItemId(metaAccountId = 42, swapId = "swap"), payload = repeat)
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(detailsWithButton(null))
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val viewModel = viewModel()
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.actionClicked(action)
            runCurrent()
            verifyNoInteractions(router, continuationLoader)

            source.value = detailsWithButton(action)
            runCurrent()
            viewModel.actionClicked(action)
            runCurrent()
            verify(router).repeatFromHistory(repeat)
            verifyNoInteractions(continuationLoader)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `route opens the saved swap after loading and ignores a missing record`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val viewModel = viewModel()
        try {
            viewModel.routeClicked()
            verifyNoInteractions(router)
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.routeClicked()
            verifyNoInteractions(router)

            val route = SwapBreakdownPayload.History(swapId = payload.swapId, firstStep = 0, lastStep = 0)
            val part = mock(SwapPartModel::class.java)
            whenever(part.breakdown).thenReturn(route)
            source.value = details(parts = listOf(part))
            runCurrent()
            viewModel.partRouteClicked(route.copy(lastStep = 1))
            verifyNoInteractions(router)
            viewModel.partRouteClicked(route)
            viewModel.routeClicked()
            verify(router).openSwapRoute(SwapBreakdownPayload.History(swapId = payload.swapId))

            source.value = null
            runCurrent()
            viewModel.routeClicked()
            viewModel.partRouteClicked(route)
            verify(router).openSwapRoute(route)
            verify(router, times(1)).openSwapRoute(SwapBreakdownPayload.History(swapId = payload.swapId))
            verifyNoInteractions(continuationLoader)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `network fees open the saved breakdown only while a fee row is available`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val viewModel = viewModel()
        val breakdown = SwapBreakdownPayload.History(swapId = payload.swapId)
        try {
            viewModel.networkFeeClicked()
            verifyNoInteractions(router)
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.networkFeeClicked()
            source.value = details()
            runCurrent()
            viewModel.networkFeeClicked()
            verifyNoInteractions(router)

            source.value = details(fee = FeeDisplay(title = "—", subtitle = null))
            runCurrent()
            viewModel.networkFeeClicked()
            verify(router).openSwapFee(breakdown)

            source.value = null
            runCurrent()
            viewModel.networkFeeClicked()
            source.value = details(fee = FeeDisplay(title = "≈ USD 1", subtitle = null))
            runCurrent()
            viewModel.backClicked()
            viewModel.networkFeeClicked()
            verify(router, times(1)).openSwapFee(breakdown)
            verifyNoInteractions(continuationLoader)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `remaining breakdowns open only while the step is available`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        whenever(detailsProvider.observeDetails(42, payload.swapId)).thenReturn(source)
        val viewModel = viewModel()
        val breakdown = SwapBreakdownPayload.History(swapId = payload.swapId, firstStep = 1)
        val card = SwapHistoryDetailsModel.Continuation(
            exchangeId = null,
            progress = "Part 1 of 2 is done",
            title = "Part 2",
            subtitle = "Ready to sign",
            firstStep = 1,
            route = SwapRouteModel(stops = emptyList()),
            fee = FeeDisplay(title = "≈ USD 1", subtitle = null),
        )
        try {
            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
            runCurrent()
            viewModel.remainingRouteClicked()
            viewModel.remainingFeeClicked()
            verifyNoInteractions(router)

            val id = SwapHistoryItemId(metaAccountId = 42, swapId = payload.swapId)
            source.value = detailsWithButton(SwapHistoryDetailsModel.Button.Continue(id), card)
            runCurrent()
            viewModel.remainingRouteClicked()
            viewModel.remainingFeeClicked()
            verify(router).openSwapRoute(breakdown)
            verify(router).openSwapFee(breakdown)
            verifyNoInteractions(continuationLoader)
            screen.cancelAndJoin()
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun detailsWithButton(
        button: SwapHistoryDetailsModel.Button?,
        continuation: SwapHistoryDetailsModel.Continuation? = null,
        parts: List<SwapPartModel> = emptyList(),
    ) = SwapHistoryDetailsModel(
        status = "Pending",
        message = null,
        date = null,
        appearance = SwapHistoryDetailsModel.Appearance.PENDING,
        rate = null,
        route = SwapRouteModel(stops = emptyList()),
        fee = null,
        accounts = emptyList(),
        parts = parts,
        support = null,
        amount = AmountModel(token = "5 DOT", fiat = null),
        assets = null,
        button = button,
        continuation = continuation,
    )

    private fun details(fee: FeeDisplay? = null, parts: List<SwapPartModel> = emptyList()) = SwapHistoryDetailsModel(
        status = "Pending",
        message = null,
        date = null,
        appearance = SwapHistoryDetailsModel.Appearance.PENDING,
        rate = null,
        route = SwapRouteModel(stops = emptyList()),
        fee = fee,
        accounts = emptyList(),
        parts = parts,
        support = null,
        amount = AmountModel(token = "5 DOT", fiat = null),
        assets = null,
    )

    private fun viewModel() = SwapHistoryDetailsViewModel(
        router = router,
        externalActions = externalActions,
        copyValueMixin = copyValueMixin,
        payload = payload,
        selectedAccountUseCase = selectedAccountUseCase,
        detailsProvider = detailsProvider,
        retryMixinFactory = retryMixinFactory,
        continuationLoader = continuationLoader,
        resourceManager = resourceManager,
        descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
    )
}
