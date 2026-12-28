package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.test_shared.any
import org.mockito.ArgumentMatchers.anyLong
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapOnChainRecoveryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistorySnapshot
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import android.util.Log
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import java.math.BigInteger
import java.math.BigDecimal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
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
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalSwapExecutionTrackerTest {

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)

    private val historyRepository = mock(SwapHistoryRepository::class.java)

    private val recoveryInteractor = mock(SwapOnChainRecoveryInteractor::class.java)

    private val depositReconciler = mock(ExternalSwapDepositReconciler::class.java)
    private val orderAnalytics = mock(ExternalSwapOrderAnalytics::class.java)
    private val tracker = ExternalSwapExecutionTracker(orderRepository, depositReconciler, orderAnalytics)
    private val first = OrderAttemptKey(1L, OrderAttemptId.fromString("review-1"))
    private val second = OrderAttemptKey(2L, OrderAttemptId.fromString("review-2"))

    @Test
    fun `history and details share one poller and the history indicator only reads local state`() = runTest {
        whenever(recoveryInteractor.reconcile(anyLong(), any())).thenReturn(Result.success(Unit))
        stubActive(first, 10)
        val otherSwap = OrderAttemptKey(first.metaAccountId, OrderAttemptId.fromString("other"))
        stubActive(otherSwap, 10)
        val firstRecord = historyRecord(first)
        val secondRecord = historyRecord(otherSwap)
        val rows = MutableStateFlow(listOf(firstRecord))
        val snapshots = rows.map { records ->
            val keys = records.mapTo(mutableSetOf()) { if (it.id == firstRecord.id) first else otherSwap }
            SwapHistorySnapshot(records = records, orderKeys = keys)
        }
        whenever(historyRepository.observeHistory(first.metaAccountId)).thenReturn(snapshots)
        whenever(historyRepository.observeHasActiveSwap(first.metaAccountId))
            .thenReturn(rows.map { records -> records.any { it.isActive } }.distinctUntilChanged())
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        val indicators = mutableListOf<Boolean>()
        backgroundScope.launch { history.hasActiveSwapFlow(first.metaAccountId).collect(indicators::add) }
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, never()).refreshExecution(first)
        verify(historyRepository, never()).observeHistory(first.metaAccountId)

        val list = backgroundScope.launch { history.observeHistory(first.metaAccountId).collect() }
        backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)

        rows.value = listOf(firstRecord, secondRecord)
        runCurrent()
        verify(orderRepository).refreshExecution(otherSwap)
        list.cancelAndJoin()
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
        verify(orderRepository).refreshExecution(otherSwap)

        rows.value = listOf(historyRecord(key = first, state = SwapStepExecution.State.Completed(BigInteger.TEN)))
        runCurrent()
        assertEquals(listOf(true, false), indicators)
    }

    @Test
    fun `visible history keeps checking a locally blocked deposit until the provider has a final result`() = runTest {
        whenever(recoveryInteractor.reconcile(anyLong(), any())).thenReturn(Result.success(Unit))
        stubActive(first, 10)
        val record = historyRecord(key = first, state = SwapStepExecution.State.Failed)
        val snapshot = SwapHistorySnapshot(records = listOf(record), orderKeys = setOf(first))
        whenever(historyRepository.observeHistory(first.metaAccountId)).thenReturn(MutableStateFlow(snapshot))
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        backgroundScope.launch { tracker.trackWhileForeground() }
        backgroundScope.launch { history.observeHistory(first.metaAccountId).collect() }

        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
    }

    @Test
    fun `cursor updates do not restart recovery and terminal delivery stops it`() = runTest {
        val pending = historyRecord(first, SwapStepExecution.State.OriginExecuted, signedHash = "hash")
        val failed = historyRecord(first, SwapStepExecution.State.DeliveryFailed, signedHash = "hash")
        val records = MutableSharedFlow<SwapHistoryRecord>(replay = 1)
        val id = pending.id
        whenever(historyRepository.observeDetails(id.metaAccountId, id.swapId)).thenReturn(records)
        whenever(recoveryInteractor.reconcile(id.metaAccountId, id.swapId)).thenReturn(Result.success(Unit))
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        val observed = mutableListOf<SwapHistoryRecord?>()
        backgroundScope.launch { history.observeDetails(id.metaAccountId, id.swapId).collect(observed::add) }
        records.emit(pending)
        runCurrent()
        records.emit(pending.copy())
        runCurrent()
        verify(recoveryInteractor, times(1)).reconcile(id.metaAccountId, id.swapId)

        advanceTimeBy(12_000)
        runCurrent()
        records.emit(failed)
        runCurrent()
        advanceTimeBy(24_000)
        runCurrent()
        verify(recoveryInteractor, times(2)).reconcile(id.metaAccountId, id.swapId)
        assertEquals(listOf(pending, failed), observed)
    }

    @Test
    fun `only an executed step with an unsettled fee triggers a receipt lookup when viewing details`() = runTest {
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        val original = historyRecord(first, state = SwapStepExecution.State.Completed(BigInteger.TEN), signedHash = "signed")
        val step = original.steps.single() as SwapHistoryStep.OnChain
        val estimate = SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = step.assetIn.id.withAmount(BigInteger.TEN))
        val pending = step.copy(execution = null, networkFees = listOf(estimate))
        val confirmed = step.copy(networkFees = listOf(estimate))
        val paid = step.copy(networkFees = listOf(estimate.copy(isEstimated = false)))
        val records = MutableStateFlow(original.copy(steps = listOf(pending)))
        val id = original.id
        whenever(historyRepository.observeDetails(id.metaAccountId, id.swapId)).thenReturn(records)
        val observed = mutableListOf<SwapHistoryRecord?>()
        backgroundScope.launch { history.observeDetails(id.metaAccountId, id.swapId).collect(observed::add) }
        runCurrent()
        verify(historyRepository, never()).refreshPaidFees(any(), any())

        val completed = original.copy(steps = listOf(confirmed))
        records.value = completed
        runCurrent()
        verify(historyRepository).refreshPaidFees(completed, listOf(0))

        val settled = original.copy(steps = listOf(paid))
        records.value = settled
        runCurrent()
        assertEquals(settled, observed.last())
        verify(historyRepository, times(1)).refreshPaidFees(any(), any())
    }

    private fun historyRecord(
        key: OrderAttemptKey,
        state: SwapStepExecution.State = SwapStepExecution.State.Signing,
        signedHash: String? = null,
    ): SwapHistoryRecord {
        val edge = SwapHistoryStep.RouteEdge(
            exchangeType = SwapExchangeType.HYDRATION,
            assetIn = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 0), symbol = "DOT", precision = 10),
            assetOut = createHistoryAsset(id = FullChainAssetId(chainId = "receive", assetId = 0), symbol = "HDX", precision = 12),
            poolId = null,
        )
        val execution = SwapStepExecution(
            chainId = "pay",
            createdAt = 1,
            signedHash = signedHash,
            blockHash = null,
            state = state,
        )
        return SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = key.metaAccountId, swapId = "swap-${key.attemptId.value}"),
            amountIn = BigDecimal.ONE,
            estimatedAmountOut = BigDecimal.TEN,
            createdAt = null,
            steps = listOf(SwapHistoryStep.OnChain(route = listOf(edge), execution = execution)),
        )
    }

    @Test
    fun `a simulated order only refreshes the provider with no on-chain reconciliation`() = runTest {
        val simulated = requireNotNull(stubActive(first, 15).value)
        whenever(simulated.isSimulated).thenReturn(true)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()

        verify(orderRepository).refreshExecution(first)
        verify(depositReconciler, never()).reconcile(first)
    }

    @Test
    fun `overlapping foreground and visible orders refresh once then only visible orders poll at their interval`() = runTest {
        val watchingFirst = stubActive(first, 15)
        stubActive(second, 30)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first, second))
        val firstScreen = backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
        val secondScreen = backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }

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
        backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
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
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, never()).refreshExecution(first)

        backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)

        val completed = mock(ExternalSwapExecution::class.java)
        whenever(completed.isFinished).thenReturn(true)
        val settled = SettledExternalOrder(swapId = "swap", result = SettledExternalOrder.Result.COMPLETED, depositSent = true, durationMillis = 1)
        doAnswer {
            statuses.value = completed
            settled
        }.`when`(orderRepository).refreshExecution(first)
        advanceTimeBy(10_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)

        advanceTimeBy(300_000)
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
        verify(orderAnalytics).orderSettled(first.metaAccountId, settled)
    }

    @Test
    fun `a temporary status error still checks the deposit and retries on the next poll`() = runTest {
        stubActive(first, 15)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        var unavailable = true
        doAnswer {
            if (unavailable) throw IOException("temporarily unavailable")
            null
        }.`when`(orderRepository).refreshExecution(first)
        mockStatic(Log::class.java).use {
            backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()
            verify(depositReconciler).reconcile(first)
            assertEquals(setOf(first), tracker.unavailableOrders.value)

            unavailable = false
            advanceTimeBy(15_000)
            runCurrent()
            verify(orderRepository, times(2)).refreshExecution(first)
            assertEquals(emptySet<OrderAttemptKey>(), tracker.unavailableOrders.value)
        }
    }

    @Test
    fun `only history detail visits retry a missing result and failed reads keep the saved result visible`() = runTest {
        val order = mock(ExternalSwapExecution::class.java)
        whenever(order.status).thenReturn(ExternalSwapExecution.Status.REFUNDED)
        whenever(order.isFinished).thenReturn(true)
        whenever(order.hasIncompleteResult).thenReturn(true)
        val saved = externalRecord(order)
        val records = MutableStateFlow(saved)
        val id = saved.id
        whenever(historyRepository.observeDetails(id.metaAccountId, id.swapId)).thenReturn(records)
        doAnswer { throw IOException("offline") }.`when`(orderRepository).refreshMissingResult(first)
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        val observed = mutableListOf<SwapHistoryRecord?>()
        mockStatic(Log::class.java).use {
            backgroundScope.launch { history.observeDetails(id.metaAccountId, id.swapId).collect() }
            runCurrent()
            verify(orderRepository, never()).refreshMissingResult(first)

            val visit = backgroundScope.launch { history.observeHistoryDetails(id.metaAccountId, id.swapId).collect(observed::add) }
            runCurrent()
            val updated = saved.copy(createdAt = 100L)
            records.value = updated
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(listOf(saved, updated), observed)
            verify(orderRepository).refreshMissingResult(first)
            visit.cancelAndJoin()

            backgroundScope.launch { history.observeHistoryDetails(id.metaAccountId, id.swapId).collect() }
            runCurrent()
            verify(orderRepository, times(2)).refreshMissingResult(first)
            verify(orderRepository, never()).refreshExecution(first)
            verify(depositReconciler, never()).reconcile(first)
            assertTrue(tracker.unavailableOrders.value.isEmpty())
        }
    }

    private fun externalRecord(order: ExternalSwapExecution): SwapHistoryRecord {
        val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
            attemptIndex = 0,
            key = first,
            state = ExternalSwapHistoryState.Created(order),
        )
        val saved = historyRecord(first)
        val edge = saved.steps.single().route.single().copy(exchangeType = SwapExchangeType.EXCHANGER_A)
        val external = SwapHistoryStep.ExchangerA(route = listOf(edge), attempts = listOf(attempt))
        return saved.copy(steps = listOf(external))
    }

    @Test
    fun `details keep the same financial status and clear the warning after a successful poll`() = runTest {
        val order = requireNotNull(stubActive(first, 10).value)
        whenever(order.status).thenReturn(ExternalSwapExecution.Status.CONFIRMING)
        val record = externalRecord(order)
        val history = SwapHistoryInteractor(
            historyRepository = historyRepository,
            executionTracker = tracker,
            recoveryInteractor = recoveryInteractor,
        )
        val records = MutableStateFlow(record)
        whenever(historyRepository.observeDetails(first.metaAccountId, record.id.swapId)).thenReturn(records)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(emptyList())
        val observed = mutableListOf<SwapHistoryRecord?>()
        var unavailable = true
        doAnswer {
            if (unavailable) throw IOException("temporarily unavailable")
            null
        }.`when`(orderRepository).refreshExecution(first)

        mockStatic(Log::class.java).use {
            backgroundScope.launch { history.observeDetails(first.metaAccountId, record.id.swapId).collect(observed::add) }
            runCurrent()
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()
            assertEquals(listOf(record, record.copy(isTrackingUnavailable = true)), observed)

            unavailable = false
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(listOf(record, record.copy(isTrackingUnavailable = true), record), observed)
            assertTrue(observed.all { it?.status == SwapHistoryRecord.Status.PENDING })
        }
    }

    @Test
    fun `provider errors are isolated from other orders and deposit reconciliation failures`() = runTest {
        stubActive(first, 10)
        stubActive(second, 10)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first, second))
        doAnswer { throw IOException("status unavailable") }.`when`(orderRepository).refreshExecution(first)
        doAnswer { throw IOException("network unavailable") }.`when`(depositReconciler).reconcile(second)

        mockStatic(Log::class.java).use {
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()

            assertEquals(setOf(first), tracker.unavailableOrders.value)
            verify(orderRepository).refreshExecution(second)
            verify(depositReconciler).reconcile(first)
            verify(depositReconciler).reconcile(second)
        }
    }

    @Test
    fun `a completed order clears its previous tracking error`() = runTest {
        val statuses = stubActive(first, 10)
        val completed = mock(ExternalSwapExecution::class.java)
        whenever(completed.isFinished).thenReturn(true)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        doAnswer { throw IOException("status unavailable") }.`when`(orderRepository).refreshExecution(first)

        mockStatic(Log::class.java).use {
            backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()
            assertEquals(setOf(first), tracker.unavailableOrders.value)

            statuses.value = completed
            advanceTimeBy(10_000)
            runCurrent()

            assertEquals(emptySet<OrderAttemptKey>(), tracker.unavailableOrders.value)
            verify(orderRepository).refreshExecution(first)
        }
    }

    @Test
    fun `leaving foreground clears tracking errors before the next session`() = runTest {
        stubActive(first, 10)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        var unavailable = true
        doAnswer {
            if (unavailable) throw IOException("status unavailable")
            null
        }.`when`(orderRepository).refreshExecution(first)

        mockStatic(Log::class.java).use {
            val foreground = backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()
            assertEquals(setOf(first), tracker.unavailableOrders.value)

            foreground.cancelAndJoin()
            assertEquals(emptySet<OrderAttemptKey>(), tracker.unavailableOrders.value)

            unavailable = false
            backgroundScope.launch { tracker.trackWhileForeground() }
            runCurrent()

            assertEquals(emptySet<OrderAttemptKey>(), tracker.unavailableOrders.value)
            verify(orderRepository, times(2)).refreshExecution(first)
        }
    }

    @Test
    fun `leaving foreground during a provider request stops further work until the next foreground`() = runTest {
        whenever(recoveryInteractor.reconcile(anyLong(), any())).thenReturn(Result.success(Unit))
        stubActive(first, 10)
        whenever(orderRepository.unfinishedOrderKeys()).thenReturn(listOf(first))
        lateinit var session: Job
        doAnswer {
            session.cancel()
            null
        }.`when`(orderRepository).refreshExecution(first)

        backgroundScope.launch { tracker.trackWhileVisible(orderRepository.observeExecution(first)) { setOf(first) }.collect() }
        session = backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository).refreshExecution(first)
        verify(depositReconciler, never()).reconcile(first)
        assertEquals(emptySet<OrderAttemptKey>(), tracker.unavailableOrders.value)

        advanceTimeBy(30_000)
        runCurrent()
        verify(orderRepository).refreshExecution(first)
        session = backgroundScope.launch { tracker.trackWhileForeground() }
        runCurrent()
        verify(orderRepository, times(2)).refreshExecution(first)
    }

    private suspend fun stubActive(key: OrderAttemptKey, pollAfterSeconds: Int?): MutableStateFlow<ExternalSwapExecution?> {
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(execution.isFinished).thenReturn(false)
        whenever(execution.awaitsProviderResult).thenReturn(true)
        whenever(execution.pollAfterSeconds).thenReturn(pollAfterSeconds)
        val statuses = MutableStateFlow<ExternalSwapExecution?>(execution)
        whenever(orderRepository.getExecutionForTracking(key)).thenAnswer { statuses.value }
        whenever(orderRepository.observeExecution(key)).thenReturn(statuses)
        return statuses
    }
}
