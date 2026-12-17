package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Test

class SwapHistoryRepeatMappingTest {

    private val pay = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 0), symbol = "PAY", precision = 6)

    private val receive = createHistoryAsset(id = FullChainAssetId(chainId = "receive", assetId = 1), symbol = "RECEIVE", precision = 12)

    @Test
    fun `repeat prefill selects the requested side and amount using its asset precision`() {
        for (direction in SwapDirection.entries) {
            val completed = record(direction = direction, requestedAmount = BigDecimal("5"))
            val params = requireNotNull(completed.repeatParams())

            val payload = params.toPayload(metaAccountId = completed.id.metaAccountId, slippage = completed.slippage)

            val specifiedIn = direction == SwapDirection.SPECIFIED_IN
            val expectedAmount = if (specifiedIn) BigInteger("5000000") else BigInteger("5000000000000")
            val expectedDirection = if (specifiedIn) SwapDirectionParcel.SPECIFIED_IN else SwapDirectionParcel.SPECIFIED_OUT
            assertEquals(expectedAmount, payload.amount)
            assertEquals(expectedDirection, payload.direction)
            assertEquals(pay.id, payload.assetIn.fullChainAssetId)
            assertEquals(receive.id, payload.assetOut.fullChainAssetId)
            assertEquals(7L, payload.metaAccountId)
            assertEquals(0.01, payload.slippage)
            assertEquals(SwapEntryPoint.RETRY, payload.source)
        }
    }

    private fun record(direction: SwapDirection, requestedAmount: BigDecimal) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "completed"),
        amountIn = BigDecimal("2"),
        estimatedAmountOut = BigDecimal("4.9"),
        requestedAmount = requestedAmount,
        direction = direction,
        createdAt = 1,
        slippage = 0.01,
        steps = listOf(
            SwapHistoryStep.OnChain(
                route = listOf(
                    SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.HYDRATION, assetIn = pay, assetOut = receive, poolId = null)
                ),
                execution = SwapStepExecution(
                    chainId = pay.id.chainId,
                    createdAt = 1,
                    signedHash = "hash",
                    blockHash = "block",
                    state = SwapStepExecution.State.Completed(receivedAmountInPlanks = BigInteger("4900000000000")),
                )
            )
        ),
    )
}
