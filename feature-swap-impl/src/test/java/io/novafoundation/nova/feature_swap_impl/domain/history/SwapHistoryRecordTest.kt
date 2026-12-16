package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryRecordTest {

    @Test
    fun `one completed batch completes all of its planned edges`() {
        val step = SwapHistoryStep.OnChain(
            route = listOf(edge(0), edge(1)),
            execution = execution(SwapStepExecution.State.Completed(BigInteger("2000000000000"))),
        )
        val record = record(step)

        assertEquals(1, record.steps.size)
        assertEquals(2, step.route.size)
        assertEquals(SwapHistoryRecord.Status.COMPLETED, step.status)
        assertEquals(SwapHistoryRecord.Status.COMPLETED, record.status)
        assertEquals(SwapHistoryReceive.Received(BigDecimal("2.000000000000")), record.receive)
    }

    @Test
    fun `completed swap input remains an estimate until an actual debit is available`() {
        val completed = onChain(SwapStepExecution.State.Completed(BigInteger.TEN))
        val saved = record(completed).copy(amountIn = BigDecimal.TEN)

        assertEquals(SwapHistoryPay.Estimated(BigDecimal.TEN), saved.pay)
    }

    @Test
    fun `origin execution is not destination completion`() {
        val record = record(onChain(SwapStepExecution.State.OriginExecuted))

        assertEquals(SwapHistoryRecord.Status.PENDING, record.status)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("2")), record.receive)
    }

    @Test
    fun `signed transaction without an outcome remains unknown`() {
        val record = record(onChain(SwapStepExecution.State.SubmissionUnknown))

        assertEquals(SwapHistoryRecord.Status.UNKNOWN, record.status)
    }

    @Test
    fun `origin lookup requires an unresolved submission with a hash`() {
        val unknown = execution(SwapStepExecution.State.SubmissionUnknown)
        val executed = execution(SwapStepExecution.State.OriginExecuted)
        val signing = execution(SwapStepExecution.State.Signing).copy(signedHash = null)

        assertTrue(unknown.needsOriginLookup)
        assertTrue(executed.needsOriginLookup)
        assertFalse(unknown.copy(signedHash = null).needsRecovery)
        assertFalse(executed.copy(signedHash = null).needsRecovery)
        assertFalse(signing.needsOriginLookup)
        assertTrue(signing.needsRecovery)
        assertFalse(execution(SwapStepExecution.State.AwaitingExecution).needsRecovery)
        assertFalse(execution(SwapStepExecution.State.DeliveryFailed).needsRecovery)
        assertFalse(execution(SwapStepExecution.State.Completed(BigInteger.TEN)).needsRecovery)
    }

    @Test
    fun `unsubmitted execution is safe to show as not started`() {
        val record = record(onChain(SwapStepExecution.State.NotSubmitted))

        assertEquals(SwapHistoryRecord.Status.NOT_STARTED, record.status)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("2")), record.receive)
    }

    @Test
    fun `unexecuted suffix keeps the original destination and distinguishes partial completion`() {
        val first = onChain(SwapStepExecution.State.Completed(BigInteger.TEN))
        val last = SwapHistoryStep.OnChain(route = listOf(edge(1)), execution = null)
        val record = record(first, last)

        assertEquals(last.assetOut.id, record.assetOut)
        assertEquals(SwapHistoryRecord.Status.PARTIALLY_COMPLETED, record.status)
        assertTrue(record.isActive)
    }

    @Test
    fun `updated step derives amounts and active state without changing the previous snapshot`() {
        val step = onChain(SwapStepExecution.State.Signing)
        val original = record(step)
        val completedStep = step.copy(execution = execution(SwapStepExecution.State.Completed(BigInteger("2000000000000"))))
        val completed = original.copy(steps = listOf(completedStep))

        assertEquals(SwapHistoryRecord.Status.PENDING, original.status)
        assertEquals(true, original.isActive)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("2")), original.receive)
        assertEquals(SwapHistoryRecord.Status.COMPLETED, completed.status)
        assertEquals(false, completed.isActive)
        assertEquals(SwapHistoryReceive.Received(BigDecimal("2.000000000000")), completed.receive)
        assertEquals(original.assetIn, completed.assetIn)
        assertEquals(original.assetOut, completed.assetOut)
    }

    @Test
    fun `external facts apply only after preceding execution steps complete`() {
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(execution.status).thenReturn(ExternalSwapExecution.Status.COMPLETED)
        whenever(execution.actualReceiveAmount).thenReturn(BigDecimal("3"))
        whenever(execution.expectedReceiveAmount).thenReturn(BigDecimal("4"))
        whenever(execution.actualPayAmount).thenReturn(BigDecimal("9"))
        val order = SwapHistoryStep.ExchangerA.OrderAttempt(
            attemptIndex = 0,
            key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("order")),
            state = ExternalSwapHistoryState.Created(execution),
        )
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(edge(1).copy(exchangeType = SwapExchangeType.EXCHANGER_A)),
            attempts = listOf(order),
        )
        val signing = onChain(SwapStepExecution.State.Signing)
        val pending = record(signing, external)
        val creation = external.copy(attempts = listOf(order.copy(state = ExternalSwapHistoryState.CreationPending)))

        assertEquals(SwapHistoryRecord.Status.PENDING, pending.status)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("2")), pending.receive)
        assertEquals(SwapHistoryRecord.Status.PENDING, record(signing, creation).status)

        val completedPrefix = onChain(SwapStepExecution.State.Completed(BigInteger.TEN))
        val completed = record(completedPrefix, external)
        assertEquals(SwapHistoryRecord.Status.COMPLETED, completed.status)
        assertEquals(SwapHistoryReceive.Received(BigDecimal("3")), completed.receive)
        assertEquals(SwapHistoryPay.Estimated(BigDecimal.ONE), completed.pay)
        assertEquals(SwapHistoryRecord.Status.UNKNOWN, record(completedPrefix, creation).status)
    }

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal.ONE,
        estimatedAmountOut = BigDecimal("2"),
        createdAt = 1,
        steps = steps.toList(),
    )

    private fun onChain(state: SwapStepExecution.State) = SwapHistoryStep.OnChain(route = listOf(edge(0)), execution = execution(state))

    private fun edge(index: Int) = SwapHistoryStep.RouteEdge(
        exchangeType = SwapExchangeType.HYDRATION,
        assetIn = createHistoryAsset(id = FullChainAssetId(chainId = "chain", assetId = index), symbol = "DOT", precision = 10),
        assetOut = createHistoryAsset(id = FullChainAssetId(chainId = "chain", assetId = index + 1), symbol = "HDX", precision = 12),
        poolId = null,
    )

    private fun execution(state: SwapStepExecution.State) = SwapStepExecution(
        chainId = "chain",
        createdAt = 1,
        signedHash = "hash",
        blockHash = null,
        state = state,
    )
}
