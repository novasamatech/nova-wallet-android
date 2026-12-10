package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.analytics.RealFeatureOpenedTracker
import io.novafoundation.nova.analytics.SwapSource
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.test_shared.RecordingAnalyticsService
import io.novafoundation.nova.test_shared.SentEvent
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigInteger

/**
 * Drives the entries the swap form receives from [SwapRouter] the way [SwapMainSettingsViewModel] subscribes to
 * them, with the real visit tracker, and checks what reaches analytics.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SwapFormRouterEntriesTest {

    private val selectedMetaAccountId = 1L

    private val otherMetaAccountId = 2L

    private val analyticsService = RecordingAnalyticsService()

    private val visitTracker = SwapFormVisitTracker(analyticsService, RealFeatureOpenedTracker(analyticsService))

    private val swapRetries = MutableSharedFlow<SwapSettingsPayload.RepeatOperation>()

    private val swapCompletions = MutableSharedFlow<Unit>()

    private val swapRouter = mock(SwapRouter::class.java)

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val selectedMetaAccount = mock(MetaAccount::class.java)

    private val appliedRetries = mutableListOf<SwapSettingsPayload.RepeatOperation>()

    @Before
    fun setUp() {
        whenever(swapRouter.observeSwapRetries()).thenReturn(swapRetries)
        whenever(swapRouter.observeSwapCompletions()).thenReturn(swapCompletions)
        whenever(selectedMetaAccount.id).thenReturn(selectedMetaAccountId)
        runBlocking {
            whenever(selectedAccountUseCase.getSelectedMetaAccount()).thenReturn(selectedMetaAccount)
        }
    }

    @Test
    fun `retry after continue opens a retry visit without abandoning the earlier one`() = runTest(UnconfinedTestDispatcher()) {
        observeEntries(SwapFormDisplay.TAB)
        visitTracker.onTabShown()
        visitTracker.onProceededToConfirmation()
        val retry = retry(metaAccountId = selectedMetaAccountId)

        deliverRetry(retry)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), screenOpened("retry"))
        assertEquals(listOf(retry), appliedRetries)
        assertEquals(SwapSource.RETRY, visitTracker.onProceededToConfirmation())
    }

    @Test
    fun `retry in a standalone form opens a retry visit`() = runTest(UnconfinedTestDispatcher()) {
        visitTracker.onFormCreated(SwapFormDisplay.STANDALONE, SwapEntryPoint.ASSET_DETAILS)
        visitTracker.onProceededToConfirmation()
        observeEntries(SwapFormDisplay.STANDALONE)
        val retry = retry(metaAccountId = selectedMetaAccountId)

        deliverRetry(retry)

        assertEvents(screenOpened("asset_details"), swapFeatureOpened(), screenOpened("retry"))
        assertEquals(listOf(retry), appliedRetries)
    }

    @Test
    fun `retry without a wallet is applied to the selected wallet`() = runTest(UnconfinedTestDispatcher()) {
        observeEntries(SwapFormDisplay.TAB)
        val retry = retry(metaAccountId = null)

        deliverRetry(retry)

        assertEvents(screenOpened("retry"), swapFeatureOpened())
        assertEquals(listOf(retry), appliedRetries)
    }

    @Test
    fun `retry of another wallet sends nothing and keeps the current visit`() = runTest(UnconfinedTestDispatcher()) {
        observeEntries(SwapFormDisplay.TAB)
        visitTracker.onTabShown()

        deliverRetry(retry(metaAccountId = otherMetaAccountId))

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened())
        assertEquals(emptyList<SwapSettingsPayload.RepeatOperation>(), appliedRetries)
        assertEquals(SwapSource.SWAPS_TAB, visitTracker.onProceededToConfirmation())
    }

    @Test
    fun `completed swap in the tab form starts a new visit from the swaps tab`() = runTest(UnconfinedTestDispatcher()) {
        observeEntries(SwapFormDisplay.TAB)
        visitTracker.onEntry(SwapEntryPoint.ASSET_DETAILS)
        visitTracker.onProceededToConfirmation()

        swapCompletions.emit(Unit)
        runCurrent()

        assertEvents(screenOpened("asset_details"), swapFeatureOpened(), screenOpened("swaps_tab"))
        assertEquals(SwapSource.SWAPS_TAB, visitTracker.onProceededToConfirmation())
    }

    @Test
    fun `standalone form does not take completions`() = runTest(UnconfinedTestDispatcher()) {
        observeEntries(SwapFormDisplay.STANDALONE)

        swapCompletions.emit(Unit)
        runCurrent()

        verify(swapRouter, never()).observeSwapCompletions()
        assertEvents()
    }

    /** Subscribes like the ViewModel's `init`: retries refill the form, completions only restart the visit. */
    private fun TestScope.observeEntries(display: SwapFormDisplay) {
        val routerEntries = SwapFormRouterEntries(swapRouter, selectedAccountUseCase, visitTracker, display)

        routerEntries.observeRetries()
            .onEach { retry -> appliedRetries += retry }
            .launchIn(backgroundScope)
        routerEntries.observeCompletions()
            .launchIn(backgroundScope)
    }

    private suspend fun TestScope.deliverRetry(retry: SwapSettingsPayload.RepeatOperation) {
        swapRetries.emit(retry)
        runCurrent()
    }

    private fun retry(metaAccountId: Long?) = SwapSettingsPayload.RepeatOperation(
        assetIn = AssetPayload(chainId = "polkadot", chainAssetId = 0),
        assetOut = AssetPayload(chainId = "polkadot", chainAssetId = 1),
        amount = BigInteger.TEN,
        direction = SwapDirectionParcel.SPECIFIED_IN,
        source = SwapEntryPoint.RETRY,
        metaAccountId = metaAccountId
    )

    private fun assertEvents(vararg expected: SentEvent) {
        assertEquals(expected.toList(), analyticsService.sentEvents)
    }

    private fun screenOpened(source: String) = SentEvent("swap_screen_opened", mapOf("source" to source))

    private fun swapFeatureOpened() = SentEvent("feature_opened", mapOf("feature_id" to "swap"))
}
