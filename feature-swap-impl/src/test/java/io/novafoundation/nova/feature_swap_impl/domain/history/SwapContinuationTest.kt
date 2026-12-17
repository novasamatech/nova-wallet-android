package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Test

class SwapContinuationTest {

    private val assets = (0..3).map { index ->
        createHistoryAsset(id = FullChainAssetId(chainId = "chain-$index", assetId = 0), symbol = "T$index", precision = 2)
    }

    private val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))

    @Test
    fun `a completed prefix funds only its actual receipt and creates the final order`() {
        val record = record(onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger("123"))), external(index = 1))

        assertEquals(
            SwapContinuation.Available(
                firstStep = 1,
                funding = SwapContinuation.Funding.Received(assets[1].id.withAmount(BigInteger("123"))),
                order = SwapContinuation.Order.New,
            ),
            record.continuation
        )
    }

    @Test
    fun `a completed batch advances one executable step although it has multiple edges`() {
        val batch = onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN)).copy(route = listOf(edge(0), edge(1)))
        val continuation = record(batch, external(index = 2)).continuation as SwapContinuation.Available

        assertEquals(1, continuation.firstStep)
        assertEquals(SwapContinuation.Funding.Received(assets[2].id.withAmount(BigInteger.TEN)), continuation.funding)
    }

    @Test
    fun `an untouched suffix resumes after the contiguous completed prefix`() {
        val first = onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN))
        val untouched = SwapHistoryStep.OnChain(route = listOf(edge(1)), execution = null)

        assertEquals(1, (record(first, untouched, external(index = 2)).continuation as SwapContinuation.Available).firstStep)
    }

    @Test
    fun `cancelling the second signature preserves the confirmed credit while a signed unknown step cannot continue`() {
        val first = onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN))
        val signed = onChain(index = 1, state = SwapStepExecution.State.SubmissionUnknown)
        val cancelled = signed.copy(
            execution = requireNotNull(signed.execution).copy(state = SwapStepExecution.State.NotSubmitted, signedHash = null, blockHash = null)
        )
        val last = external(index = 2)

        val remaining = record(first, cancelled, last)
        val submitted = record(first, signed, last)
        val continuation = remaining.continuation as SwapContinuation.Available
        assertEquals(listOf(first), remaining.completedOnChainSteps)
        assertEquals(1, continuation.firstStep)
        assertEquals(SwapContinuation.Funding.Received(assets[1].id.withAmount(BigInteger.TEN)), continuation.funding)
        assertEquals(listOf(first), submitted.completedOnChainSteps)
        assertEquals(SwapContinuation.Unavailable, submitted.continuation)
        assertEquals(null, submitted.repeatParams())
    }

    @Test
    fun `normal submission stays on deposit until the provider acknowledges it or tracking fails`() {
        val order = execution(index = 0).copy(signedHash = "signed", depositState = DepositState.Submitted)
        val waiting = record(external(index = 0, execution = order))
        val unavailable = waiting.copy(isTrackingUnavailable = true)
        val unknown = order.copy(depositState = DepositState.SubmissionUnknown)
        val submitting = order.copy(depositState = DepositState.Submitting)
        val confirmed = order.copy(status = ExternalSwapExecution.Status.CONFIRMING)

        assertEquals(false, waiting.needsTrackingRecovery)
        assertEquals(false, record(external(index = 0, execution = submitting)).needsTrackingRecovery)
        assertEquals(true, record(external(index = 0, execution = unknown)).needsTrackingRecovery)
        assertEquals(true, unavailable.needsTrackingRecovery)
        assertEquals(waiting.status, unavailable.status)
        assertEquals(waiting.receive, unavailable.receive)
        assertEquals(SwapContinuation.Unavailable, unavailable.continuation)
        assertEquals(null, unavailable.repeatParams())
        assertEquals(false, record(external(index = 0, execution = confirmed)).copy(isTrackingUnavailable = true).needsTrackingRecovery)
    }

    @Test
    fun `an unpaid direct order retains its provider attempt`() {
        val execution = execution(index = 0)
        val continuation = record(external(index = 0, execution = execution)).continuation as SwapContinuation.Available

        assertEquals(0, continuation.firstStep)
        assertEquals(SwapContinuation.Funding.Direct, continuation.funding)
        assertEquals(SwapContinuation.Order.Unpaid(key = key, execution = execution), continuation.order)
    }

    @Test
    fun `a lost creation response is distinct from a saved unpaid provider order`() {
        val pending = SwapHistoryStep.ExchangerA.OrderAttempt(attemptIndex = 0, key = key, state = ExternalSwapHistoryState.CreationPending)
        val step = external(index = 0).copy(attempts = listOf(pending))
        val active = pending.copy(state = ExternalSwapHistoryState.Creating)
        assertEquals(SwapContinuation.Unavailable, record(step.copy(attempts = listOf(active))).continuation)
        val continuation = record(step).continuation as SwapContinuation.Available

        assertEquals(SwapContinuation.Order.CreationInterrupted(key), continuation.order)
        assertEquals(SwapContinuation.Funding.Direct, continuation.funding)
    }

    @Test
    fun `origin execution unknown submission signing and failed transfer do not prove a receipt`() {
        val states = listOf(
            SwapStepExecution.State.Signing,
            SwapStepExecution.State.OriginExecuted,
            SwapStepExecution.State.AwaitingExecution,
            SwapStepExecution.State.SubmissionUnknown,
            SwapStepExecution.State.Failed,
            SwapStepExecution.State.NotSubmitted,
        )
        states.forEach { state ->
            assertEquals(state.toString(), SwapContinuation.Unavailable, record(onChain(index = 0, state = state), external(index = 1)).continuation)
        }
    }

    @Test
    fun `empty or negative receipts never fund a new deposit`() {
        listOf(BigInteger.ZERO, BigInteger.ONE.negate()).forEach { amount ->
            val completed = onChain(index = 0, state = SwapStepExecution.State.Completed(amount))
            assertEquals(SwapContinuation.Unavailable, record(completed, external(index = 1)).continuation)
        }
    }

    @Test
    fun `a signed suffix cannot be treated as untouched even with not submitted state`() {
        val completed = onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN))
        val signed = onChain(index = 1, state = SwapStepExecution.State.NotSubmitted)

        assertEquals(SwapContinuation.Unavailable, record(completed, signed, external(index = 2)).continuation)
    }

    @Test
    fun `disconnected routes and completion beyond an untouched step cannot be continued`() {
        val completed = onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN))
        assertEquals(SwapContinuation.Unavailable, record(completed, external(index = 2)).continuation)
        val untouched = SwapHistoryStep.OnChain(route = listOf(edge(0)), execution = null)
        val laterCompleted = onChain(index = 1, state = SwapStepExecution.State.Completed(BigInteger.TEN))
        assertEquals(SwapContinuation.Unavailable, record(untouched, laterCompleted, external(index = 2)).continuation)
    }

    @Test
    fun `active signing sent unknown rejected and closed deposits cannot be continued`() {
        listOf(DepositState.Signing, DepositState.Submitted, DepositState.SubmissionUnknown, DepositState.Rejected, DepositState.Closed).forEach { state ->
            assertEquals(SwapContinuation.Unavailable, record(external(index = 0, execution = execution(index = 0).copy(depositState = state))).continuation)
        }
    }

    @Test
    fun `a hash or changed order assets invalidates ready to submit state`() {
        val ready = execution(index = 0)
        listOf(ready.copy(signedHash = "signed"), ready.copy(payAsset = assets[2].id), ready.copy(receiveAsset = assets[2].id)).forEach { order ->
            assertEquals(SwapContinuation.Unavailable, record(external(index = 0, execution = order)).continuation)
        }
    }

    @Test
    fun `provider progress and terminal statuses invalidate an unpaid order`() {
        ExternalSwapExecution.Status.values().filter { it != ExternalSwapExecution.Status.AWAITING_DEPOSIT }.forEach { status ->
            val order = execution(index = 0).copy(status = status)
            assertEquals(status.toString(), SwapContinuation.Unavailable, record(external(index = 0, execution = order)).continuation)
        }
    }

    @Test
    fun `an attempt from a different wallet is unavailable`() {
        val order = external(index = 0, execution = execution(index = 0))
        val foreign = order.attempts.single().copy(key = key.copy(metaAccountId = 99))

        assertEquals(SwapContinuation.Unavailable, record(order.copy(attempts = listOf(foreign))).continuation)
    }

    @Test
    fun `no attempt in a direct order and an on chain only route do not offer continuation`() {
        assertEquals(SwapContinuation.Unavailable, record(external(index = 0)).continuation)
        assertEquals(SwapContinuation.Unavailable, record(onChain(index = 0, state = SwapStepExecution.State.Completed(BigInteger.TEN))).continuation)
    }

    private fun edge(index: Int) = SwapHistoryStep.RouteEdge(
        exchangeType = SwapExchangeType.HYDRATION,
        assetIn = assets[index],
        assetOut = assets[index + 1],
        poolId = null,
    )

    private fun onChain(index: Int, state: SwapStepExecution.State) = SwapHistoryStep.OnChain(
        route = listOf(edge(index)),
        execution = SwapStepExecution(chainId = assets[index].id.chainId, createdAt = 1, signedHash = "hash-$index", blockHash = "block", state = state),
    )

    private fun external(index: Int, execution: ExternalSwapExecution? = null) = SwapHistoryStep.ExchangerA(
        route = listOf(edge(index).copy(exchangeType = SwapExchangeType.EXCHANGER_A)),
        attempts = execution?.let {
            listOf(SwapHistoryStep.ExchangerA.OrderAttempt(attemptIndex = 0, key = key, state = ExternalSwapHistoryState.Created(it)))
        }.orEmpty(),
    )

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal("1000"),
        estimatedAmountOut = BigDecimal("999"),
        createdAt = 1,
        steps = steps.toList(),
    )

    private fun execution(index: Int) = ExternalSwapExecution(
        orderId = "provider-order",
        payAsset = assets[index].id,
        receiveAsset = assets[index + 1].id,
        payAmount = BigDecimal.ONE,
        expectedReceiveAmount = BigDecimal.TEN,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit",
        payoutAddress = "payout",
        refundAddress = "refund",
        signedHash = null,
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        status = ExternalSwapExecution.Status.AWAITING_DEPOSIT,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = DepositState.ReadyToSubmit,
    )
}
