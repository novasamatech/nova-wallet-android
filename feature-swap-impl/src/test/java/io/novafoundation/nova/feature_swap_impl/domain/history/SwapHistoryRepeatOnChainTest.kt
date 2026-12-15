package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwapHistoryRepeatOnChainTest {

    private val firstAsset = createHistoryAsset(id = FullChainAssetId(chainId = "first", assetId = 0), symbol = "FIRST", precision = 6)

    private val intermediate = createHistoryAsset(id = FullChainAssetId(chainId = "intermediate", assetId = 0), symbol = "MIDDLE", precision = 12)

    private val target = createHistoryAsset(id = FullChainAssetId(chainId = "target", assetId = 0), symbol = "LAST", precision = 12)

    @Test
    fun `known failed second step repeats using confirmed intermediate amount and original target`() {
        val record = record(
            step(firstAsset, intermediate, SwapStepExecution.State.Completed(BigInteger.valueOf(123))),
            step(intermediate, target, SwapStepExecution.State.Failed),
        )
        val repeat = requireNotNull(record.repeatParams())

        assertEquals(intermediate.id, repeat.assetIn)
        assertEquals(target.id, repeat.assetOut)
        assertEquals(BigInteger.valueOf(123), repeat.amountInPlanks)
    }

    @Test
    fun `unknown signed origin and pending destination never expose repeat`() {
        listOf(
            SwapStepExecution.State.SubmissionUnknown,
            SwapStepExecution.State.AwaitingExecution,
            SwapStepExecution.State.OriginExecuted,
        ).forEach { state ->
            val record = record(step(firstAsset, intermediate, SwapStepExecution.State.Completed(BigInteger.TEN)), step(intermediate, target, state))

            assertNull(record.repeatParams())
        }
    }

    @Test
    fun `a failed delivery is terminal without making spent funds available again`() {
        val failed = record(step(firstAsset, target, SwapStepExecution.State.DeliveryFailed))

        assertEquals(SwapHistoryRecord.Status.FAILED, failed.status)
        assertEquals(false, failed.isActive)
        assertEquals(SwapContinuation.Unavailable, failed.continuation)
        assertNull(failed.repeatParams())
    }

    @Test
    fun `completed operation repeats original input while missing precision hides action`() {
        val completed = record(step(firstAsset, target, SwapStepExecution.State.Completed(BigInteger.TEN)))
        val missing = firstAsset.copy(chainAsset = null)
        val unknownAsset = record(step(missing, target, SwapStepExecution.State.Completed(BigInteger.TEN)))

        assertEquals(BigInteger.valueOf(1_500_000), completed.repeatParams()?.amountInPlanks)
        assertEquals(firstAsset.id, completed.repeatParams()?.assetIn)
        assertNull(unknownAsset.repeatParams())
    }

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal("1.5"),
        estimatedAmountOut = BigDecimal.TEN,
        createdAt = null,
        steps = steps.toList(),
    )

    private fun step(from: SwapHistoryStep.Asset, to: SwapHistoryStep.Asset, state: SwapStepExecution.State) = SwapHistoryStep.OnChain(
        route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.HYDRATION, assetIn = from, assetOut = to, poolId = null)),
        execution = SwapStepExecution(chainId = from.id.chainId, createdAt = 1, signedHash = "hash", blockHash = null, state = state),
    )
}
