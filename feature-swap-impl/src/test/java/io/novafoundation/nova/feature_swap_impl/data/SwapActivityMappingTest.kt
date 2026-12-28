package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepStatusJoin
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.data.exchanger.toExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapActivityMappingTest {

    @Test
    fun `continuation candidates include pending transfers and exclude completed and unrelated swaps`() {
        val first = step(SwapStepExecutionLocal.State.COMPLETED)
        val last = step().copy(type = SwapStepLocal.Type.EXCHANGER_A, position = 1)
        val unrelated = step(SwapStepExecutionLocal.State.AWAITING_EXECUTION).copy(swapId = "unrelated")

        assertEquals(listOf(first.swapId), listOf(first, last, unrelated).activeExchangeIds())
        assertEquals(listOf(first.swapId), listOf(first.copy(executionState = SwapStepExecutionLocal.State.ORIGIN_EXECUTED), last).activeExchangeIds())
        assertEquals(emptyList<String>(), listOf(first, unrelated).activeExchangeIds())
    }

    @Test
    fun `on-chain projection matches full records for every state and an unfinished suffix`() {
        val states = listOf(null) + SwapStepExecutionLocal.State.entries
        for (first in states) {
            for (last in states) {
                val projection = listOf(step(first), step(last).copy(position = 1))
                assertMatches(projection, listOf(onChain(first), onChain(last)))
            }
        }
    }

    @Test
    fun `provider precedence matches full records before and after each prefix outcome`() {
        val prefixes = listOf(
            null,
            SwapStepExecutionLocal.State.COMPLETED,
            SwapStepExecutionLocal.State.FAILED,
            SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN,
        )
        for (provider in listOf(null) + ExchangerAOrderStatusLocal.State.entries) {
            for (submission in listOf(null) + ExchangerAOrderLocal.Submission.State.entries) {
                for (blocked in listOf(false, true)) {
                    for (closed in listOf(false, true)) {
                        val saved = order(provider, submission, blocked, closed)
                        val external = external(ExternalSwapHistoryState.Created(checkNotNull(saved.toExecution())))
                        val projection = step().copy(
                            type = SwapStepLocal.Type.EXCHANGER_A,
                            orderAttemptId = "attempt",
                            createdOrderId = "provider",
                            blockReason = saved.order.created?.blockReason,
                            submissionState = submission,
                            providerState = provider,
                            depositClosed = saved.status?.depositClosed,
                        )
                        assertMatches(listOf(projection), listOf(external))
                        for (prefix in prefixes) {
                            assertMatches(listOf(projection.copy(position = 1), step(prefix)), listOf(onChain(prefix), external))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `creation with either session ownership and a missing attempt preserve activity`() {
        val projection = step().copy(type = SwapStepLocal.Type.EXCHANGER_A, orderAttemptId = "attempt")
        for (state in listOf(ExternalSwapHistoryState.Creating, ExternalSwapHistoryState.CreationPending)) {
            assertMatches(listOf(projection), listOf(external(state)))
        }
        val notStarted = projection.copy(orderAttemptId = null)
        assertFalse(listOf(notStarted).hasActiveSwap())
        assertTrue(listOf(step(SwapStepExecutionLocal.State.COMPLETED), notStarted.copy(position = 1)).hasActiveSwap())
    }

    @Test
    fun `empty and multiple swaps do not merge their progress`() {
        val complete = step(SwapStepExecutionLocal.State.COMPLETED)
        val idle = step().copy(swapId = "other")
        assertFalse(emptyList<SwapStepStatusJoin>().hasActiveSwap())
        assertFalse(listOf(complete, idle).hasActiveSwap())
        assertTrue(listOf(complete, idle.copy(executionState = SwapStepExecutionLocal.State.SIGNING)).hasActiveSwap())
    }

    private fun assertMatches(projection: List<SwapStepStatusJoin>, steps: List<SwapHistoryStep>) {
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
            amountIn = BigDecimal.ONE,
            estimatedAmountOut = BigDecimal.ONE,
            createdAt = null,
            steps = steps,
        )
        assertEquals(
            projection.joinToString { "${it.executionState}/${it.providerState}/${it.submissionState}/${it.blockReason}/${it.depositClosed}" },
            record.isActive,
            projection.hasActiveSwap(),
        )
    }

    private fun step(state: SwapStepExecutionLocal.State? = null) = SwapStepStatusJoin(
        swapId = "swap",
        position = 0,
        type = SwapStepLocal.Type.ON_CHAIN,
        executionState = state,
        orderAttemptId = null,
        createdOrderId = null,
        blockReason = null,
        submissionState = null,
        providerState = null,
        depositClosed = null,
    )

    private fun onChain(state: SwapStepExecutionLocal.State?) = SwapHistoryStep.OnChain(
        route = listOf(edge()),
        execution = state?.let {
            mapSwapStepExecutionFromLocal(
                SwapStepExecutionLocal(
                    sessionId = "session", confirmedFees = emptyList(), chainId = "chain", createdAt = 1,
                    state = it, amountInPlanks = "1", estimatedAmountOutPlanks = "1", limitInPlanks = "1", specifiedIn = true,
                    signedHash = null, blockHash = null, receivedAmountInPlanks = "1", executingAccount = null,
                    signingAccount = null, executionType = null,
                )
            )
        },
    )

    private fun external(state: ExternalSwapHistoryState) = SwapHistoryStep.ExchangerA(
        route = listOf(edge().copy(exchangeType = SwapExchangeType.EXCHANGER_A)),
        attempts = listOf(
            SwapHistoryStep.ExchangerA.OrderAttempt(
                attemptIndex = 0,
                key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt")),
                state = state,
            )
        ),
    )

    private fun edge(): SwapHistoryStep.RouteEdge {
        val asset = SwapHistoryStep.Asset(id = FullChainAssetId(chainId = "chain", assetId = 0), chainAsset = null)
        return SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.HYDRATION, assetIn = asset, assetOut = asset, poolId = null)
    }

    private fun order(
        provider: ExchangerAOrderStatusLocal.State?,
        submission: ExchangerAOrderLocal.Submission.State?,
        blocked: Boolean,
        closed: Boolean,
    ): ExchangerAOrderWithStatus {
        val saved = ExchangerAOrderLocal(
            metaId = 7,
            orderAttemptId = "attempt",
            payChainId = "chain",
            payAssetId = 0,
            receiveChainId = "chain",
            receiveAssetId = 0,
            exchangerPayAssetId = 0,
            exchangerReceiveAssetId = 0,
            payAmount = "1",
            estimatedReceiveAmount = "1",
            payoutAddress = "payout",
            refundAddress = "refund",
            created = ExchangerAOrderLocal.Created(
                orderId = "provider",
                deposit = ExchangerAOrderLocal.Deposit(pollAfterSeconds = 10, depositAddress = "deposit"),
                amounts = ExchangerAOrderLocal.Amounts(payAmount = "1", receiveAmount = "1"),
                blockReason = if (blocked) ExchangerAOrderLocal.BlockReason.NOT_AWAITING_DEPOSIT else null,
            ),
            submission = submission?.let { ExchangerAOrderLocal.Submission(state = it, signingOwner = "owner", attempt = 0) },
        )
        val status = provider?.let {
            ExchangerAOrderStatusLocal(
                orderId = "provider", state = it, depositClosed = closed, pollAfterSeconds = null, expectedPayAmount = null,
                expectedReceiveAmount = null, actualPayAmount = null, actualReceiveAmount = null, refundAmount = null,
                depositTxHash = null, payoutTxHash = null, refundTxHash = null, createdAt = null, updatedAt = null,
            )
        }
        return ExchangerAOrderWithStatus(order = saved, status = status)
    }
}
