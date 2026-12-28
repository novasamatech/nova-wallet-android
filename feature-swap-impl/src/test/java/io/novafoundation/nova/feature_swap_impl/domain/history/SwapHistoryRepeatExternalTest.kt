package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwapHistoryRepeatExternalTest {

    private val origin = createHistoryAsset(id = FullChainAssetId(chainId = "hydration", assetId = 0), symbol = "HDX", precision = 12)

    private val intermediate = createHistoryAsset(id = FullChainAssetId(chainId = "hub", assetId = 1), symbol = "DOT", precision = 2)

    private val target = createHistoryAsset(id = FullChainAssetId(chainId = "bittensor", assetId = 0), symbol = "TAO", precision = 9)

    private val payAsset = requireNotNull(intermediate.chainAsset)

    @Test
    fun `a mixed refund repeats from the actual returned intermediate asset`() {
        val execution = execution(status = Status.REFUNDED).copy(refundAmount = BigDecimal("8.75"))
        val expected = SwapHistoryRepeat(assetIn = intermediate.id, assetOut = target.id, specifiedAmountPlanks = BigInteger("875"))

        assertEquals(expected, execution.repeatParams(payAsset))
        assertEquals(expected, record(execution).repeatParams())
    }

    @Test
    fun `a proven rejected deposit repeats the order amount after prefix fees`() {
        val execution = execution(status = Status.DEPOSIT_FAILED).copy(depositState = DepositState.Rejected)
        val expected = SwapHistoryRepeat(assetIn = intermediate.id, assetOut = target.id, specifiedAmountPlanks = BigInteger("950"))

        assertEquals(expected, execution.repeatParams(payAsset))
        assertEquals(expected, record(execution).repeatParams())
    }

    @Test
    fun `an unsigned blocked order can repeat but a saved hash prevents treating it as unspent`() {
        val blocked = execution(status = Status.DEPOSIT_BLOCKED).copy(signedHash = null)
        assertEquals(BigInteger("950"), blocked.repeatParams(payAsset)?.specifiedAmountPlanks)
        assertNull(blocked.copy(signedHash = "signed").repeatParams(payAsset))
        assertNull(blocked.copy(depositState = DepositState.Signing).repeatParams(payAsset))
    }

    @Test
    fun `expiry cannot make an unknown signed deposit safe to repeat`() {
        val expired = execution(status = Status.EXPIRED)
        assertNull(expired.repeatParams(payAsset))
        assertNull(record(expired).repeatParams())
        assertEquals(BigInteger("950"), expired.copy(signedHash = null).repeatParams(payAsset)?.specifiedAmountPlanks)
    }

    @Test
    fun `provider deposit facts prevent repeating a rejected or unsigned expired order`() {
        val rejected = execution(status = Status.DEPOSIT_FAILED).copy(depositState = DepositState.Rejected)
        val expired = execution(status = Status.EXPIRED).copy(signedHash = null)
        for (execution in listOf(rejected, expired)) {
            assertNull(execution.copy(depositTxHash = "provider").repeatParams(payAsset))
            assertNull(execution.copy(actualPayAmount = BigDecimal.ONE).repeatParams(payAsset))
        }
    }

    @Test
    fun `unknown amounts and active or failed provider states never invent retry funding`() {
        val refunded = execution(status = Status.REFUNDED)
        for (amount in listOf(null, BigDecimal.ZERO, BigDecimal("-1"), BigDecimal("0.001"))) {
            assertNull(refunded.copy(refundAmount = amount).repeatParams(payAsset))
        }
        for (status in listOf(Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN, Status.FAILED)) {
            assertNull(execution(status).repeatParams(payAsset))
        }
        assertNull(refunded.copy(refundAmount = BigDecimal.ONE).repeatParams(requireNotNull(origin.chainAsset)))
    }

    private fun record(execution: ExternalSwapExecution): SwapHistoryRecord {
        val prefix = SwapHistoryStep.OnChain(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.HYDRATION, assetIn = origin, assetOut = intermediate, poolId = null)),
            execution = SwapStepExecution(
                chainId = origin.id.chainId,
                createdAt = 1,
                signedHash = "prefix",
                blockHash = "block",
                state = SwapStepExecution.State.Completed(receivedAmountInPlanks = BigInteger("1000")),
            )
        )
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.EXCHANGER_A, assetIn = intermediate, assetOut = target, poolId = null)),
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = OrderAttemptKey(metaAccountId = 1, attemptId = OrderAttemptId.fromString("attempt")),
                    state = ExternalSwapHistoryState.Created(execution),
                )
            ),
        )
        return SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 1, swapId = "swap"),
            amountIn = BigDecimal("99999"),
            estimatedAmountOut = BigDecimal.ONE,
            createdAt = 1,
            steps = listOf(prefix, external),
        )
    }

    private fun execution(status: Status) = ExternalSwapExecution(
        orderId = "order",
        payAsset = intermediate.id,
        receiveAsset = target.id,
        payAmount = BigDecimal("9.50"),
        expectedReceiveAmount = BigDecimal.ONE,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit",
        payoutAddress = "payout",
        refundAddress = "refund",
        signedHash = "signed",
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        status = status,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = DepositState.Closed,
    )
}
