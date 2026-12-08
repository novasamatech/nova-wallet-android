package io.novafoundation.nova.feature_swap_impl.domain.swap

import android.util.Log
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalSwapExecutionTrackerTest {

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)
    private val depositReconciler = mock(ExternalSwapDepositReconciler::class.java)
    private val tracker = ExternalSwapExecutionTracker(orderRepository, depositReconciler)
    private val first = OrderAttemptKey(1L, OrderAttemptId.fromString("review-1"))
    private val second = OrderAttemptKey(2L, OrderAttemptId.fromString("review-2"))

    @Test
    fun `history and details share one poller and the history indicator only reads local state`() = runTest {
        stubActive(first, 10)
        val otherSwap = OrderAttemptKey(first.metaAccountId, OrderAttemptId.fromString("other"))
        stubActive(otherSwap, 10)
        val firstEntry = historyEntry(first)
        val secondEntry = historyEntry(otherSwap)
        val rows = MutableStateFlow(listOf(firstEntry))
        `when`(orderRepository.observeHistory(first.metaAccountId)).thenReturn(rows)
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        val history = SwapHistoryInteractor(orderRepository, tracker)
        val indicators = mutableListOf<Boolean>()
        backgroundScope.launch { history.hasActiveSwapFlow(first.metaAccountId).collect(indicators::add) }
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, never()).refreshExecution(first)

        val list = backgroundScope.launch { history.observeHistory(first.metaAccountId).collect() }
        backgroundScope.launch { tracker.observeVisible(first).collect() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)

        rows.value = listOf(firstEntry, secondEntry)
        runCurrent()
        verify(orderRepository).refreshExecution(otherSwap)
        list.cancelAndJoin()
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
        verify(orderRepository).refreshExecution(otherSwap)

        rows.value = listOf(firstEntry.copy(status = SwapHistoryEntry.Status.COMPLETED))
        runCurrent()
        assertEquals(listOf(true, false), indicators)
    }

    @Test
    fun `visible history keeps checking a locally blocked deposit until the provider has a final result`() = runTest {
        stubActive(first, 10)
        val entry = historyEntry(first).copy(status = SwapHistoryEntry.Status.FAILED)
        `when`(orderRepository.observeHistory(first.metaAccountId)).thenReturn(MutableStateFlow(listOf(entry)))
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        val history = SwapHistoryInteractor(orderRepository, tracker)
        backgroundScope.launch { tracker.trackWhileForeground() }
        backgroundScope.launch { history.observeHistory(first.metaAccountId).collect() }

        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
    }

    private fun historyEntry(key: OrderAttemptKey) = SwapHistoryEntry(
        id = SwapHistoryItemId(key.metaAccountId, key.attemptId.value),
        createdAt = null,
        assetIn = FullChainAssetId("pay", 0),
        assetOut = FullChainAssetId("receive", 0),
        amountIn = BigDecimal.ONE,
        receive = SwapHistoryReceive.Estimated(BigDecimal.TEN),
        status = SwapHistoryEntry.Status.PENDING,
    )

    @Test
    fun `overlapping foreground and visible orders refresh once then only visible orders poll at their interval`() = runTest {
        val watchingFirst = stubActive(first, 15)
        stubActive(second, 30)
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first, second))
        val firstScreen = backgroundScope.launch { tracker.observeVisible(first).collect() }
        val secondScreen = backgroundScope.launch { tracker.observeVisible(first).collect() }

        val foregroundSession = backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)
        verify(orderRepository).refreshExecution(second)
        verify(depositReconciler).reconcile(first)
        verify(depositReconciler).reconcile(second)

        firstScreen.cancelAndJoin()
        advanceTimeBy(14_999)
        verify(orderRepository).refreshExecution(first)
        advanceTimeBy(1)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)

        secondScreen.cancelAndJoin()
        advanceTimeBy(75_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
        verify(orderRepository).refreshExecution(second)

        foregroundSession.cancelAndJoin()
        backgroundScope.launch { tracker.observeVisible(first).collect() }
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
        assertTrue(watchingFirst.subscriptionCount.value > 0)
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, times(3)).refreshExecution(first)
        verify(orderRepository, times(2)).refreshExecution(second)
    }

    @Test
    fun `an order created after launch starts tracking when shown and stops at the final status`() = runTest {
        val statuses = stubActive(first, null)
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, never()).refreshExecution(first)

        backgroundScope.launch { tracker.observeVisible(first).collect() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)

        val completed = mock(ExternalSwapExecution::class.java)
        `when`(completed.isFinished).thenReturn(true)
        doAnswer { statuses.value = completed }.`when`(orderRepository).refreshExecution(first)
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)

        advanceTimeBy(300_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
    }

    @Test
    fun `a temporary status error still checks the deposit and retries on the next poll`() = runTest {
        stubActive(first, 15)
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        doAnswer { throw IOException("temporarily unavailable") }.`when`(orderRepository).refreshExecution(first)
        mockStatic(Log::class.java).use {
            backgroundScope.launch { tracker.observeVisible(first).collect() }
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()
            verify(depositReconciler).reconcile(first)
            advanceTimeBy(15_000)
            runCurrent()
            verify(orderRepository, times(2)).refreshExecution(first)
        }
    }

    @Test
    fun `leaving foreground during a provider request stops further work until the next foreground`() = runTest {
        stubActive(first, 10)
        `when`(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        lateinit var session: Job
        doAnswer { session.cancel() }.`when`(orderRepository).refreshExecution(first)

        backgroundScope.launch { tracker.observeVisible(first).collect() }
        session = backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)
        verify(depositReconciler, never()).reconcile(first)

        advanceTimeBy(30_000)
        runCurrent()
        verify(orderRepository).refreshExecution(first)
        session = backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
    }

    private suspend fun stubActive(key: OrderAttemptKey, pollAfterSeconds: Int?): MutableStateFlow<ExternalSwapExecution?> {
        val execution = mock(ExternalSwapExecution::class.java)
        `when`(execution.isFinished).thenReturn(false)
        `when`(execution.pollAfterSeconds).thenReturn(pollAfterSeconds)
        val statuses = MutableStateFlow<ExternalSwapExecution?>(execution)
        `when`(orderRepository.getExecution(key)).thenAnswer { statuses.value }
        `when`(orderRepository.observeExecution(key)).thenReturn(statuses)
        return statuses
    }
}
