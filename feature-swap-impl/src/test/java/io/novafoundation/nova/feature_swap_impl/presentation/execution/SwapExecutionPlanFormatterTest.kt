package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeSegmentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.Mockito.mock

class SwapExecutionPlanFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { it.arguments.firstOrNull()?.toString() }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val stagesFormatter = SwapStagesFormatter(resourceManager = resourceManager)

    private val source = AssetPayload(chainId = "source-chain-id", chainAssetId = 0)

    private val intermediate = AssetPayload(chainId = "source-chain-id", chainAssetId = 1)

    private val hub = AssetPayload(chainId = "hub-chain-id", chainAssetId = 0)

    private val deposit = AssetPayload(chainId = "deposit-chain-id", chainAssetId = 0)

    private val receive = AssetPayload(chainId = "receive-chain-id", chainAssetId = 0)

    @Test
    fun `direct ChangeNOW exposes all upcoming stages before an order exists`() {
        val formatter = formatter(
            segments = listOf(segment(assetIn = deposit, assetOut = receive)),
            route = listOf(edge(assetIn = deposit, assetOut = receive, exchangeType = SwapExchangeType.EXCHANGER_A)),
        )

        val stages = formatter.preparing()

        assertEquals(
            listOf(R.string.swap_external_deposit_stage, R.string.swap_external_confirmation_stage, R.string.swap_external_payout_stage)
                .map { it.toString() },
            stages.map { it.title },
        )
        assertEquals(List(3) { SwapStageStatus.UPCOMING }, stages.map { it.status })
    }

    @Test
    fun `a mixed plan counts executable operations instead of raw route hops`() {
        val formatter = mixedFormatter()

        val stages = formatter.preparing()

        assertEquals(3, stages.size)
        assertEquals(List(3) { SwapStageStatus.UPCOMING }, stages.map { it.status })
        assertEquals("ChangeNOW", stages.last().title)
    }

    @Test
    fun `progress updates the active operation and retains the upcoming provider`() {
        val formatter = mixedFormatter()

        val firstOperation = formatter.inProgress(stepIndex = 0)
        val secondOperation = formatter.inProgress(stepIndex = 1)

        assertEquals(
            listOf(SwapStageStatus.ACTIVE, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING),
            firstOperation.map { it.status },
        )
        assertEquals(
            listOf(SwapStageStatus.COMPLETED, SwapStageStatus.ACTIVE, SwapStageStatus.UPCOMING),
            secondOperation.map { it.status },
        )
        assertEquals(firstOperation.map { it.title }, secondOperation.map { it.title })
        assertEquals("ChangeNOW", secondOperation.last().title)
    }

    @Test
    fun `preparing the deposit completes just the on-chain operations`() {
        val formatter = mixedFormatter()

        val stages = formatter.deposit(SwapStageStatus.ACTIVE)

        assertEquals(
            listOf(SwapStageStatus.COMPLETED, SwapStageStatus.COMPLETED, SwapStageStatus.ACTIVE),
            stages.map { it.status },
        )
        assertEquals(formatter.preparing().map { it.title }, stages.map { it.title })
    }

    @Test
    fun `review after the transfer keeps provider stages without duplicating completed operations`() {
        val formatter = mixedFormatter()
        val record = mock(SwapHistoryRecord::class.java)
        val transfer = mock(SwapHistoryStep.OnChain::class.java)
        val exchange = mock(SwapHistoryStep.ExchangerA::class.java)
        whenever(record.steps).thenReturn(listOf(transfer, exchange))
        whenever(record.completedOnChainSteps).thenReturn(listOf(transfer))
        val route = SwapRemainingRoute.Available(
            record = record,
            credit = ChainAssetIdWithAmount(chainAssetId = deposit.fullChainAssetId, amount = BigInteger.TEN),
        )

        val review = SwapExecutionProgress.Remaining(route = route, reason = SwapExecutionProgress.Remaining.Reason.REVIEW)
        val unknown = SwapExecutionProgress.Remaining(route = route, reason = SwapExecutionProgress.Remaining.Reason.CREATION_UNKNOWN)

        assertEquals(List(3) { SwapStageStatus.UPCOMING }, formatter.remaining(review, emptyMap()).map { it.status })
        assertEquals(
            listOf(SwapStageStatus.UNKNOWN, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING),
            formatter.remaining(unknown, emptyMap()).map { it.status },
        )
    }

    @Test
    fun `a completed onchain route retains all executable operations`() {
        val formatter = formatter(
            segments = listOf(segment(assetIn = source, assetOut = hub), segment(assetIn = hub, assetOut = deposit)),
            route = listOf(
                edge(assetIn = source, assetOut = intermediate, exchangeType = SwapExchangeType.HYDRATION),
                edge(assetIn = intermediate, assetOut = hub, exchangeType = SwapExchangeType.CROSS_CHAIN),
                edge(assetIn = hub, assetOut = deposit, exchangeType = SwapExchangeType.CROSS_CHAIN),
            ),
        )

        val stages = formatter.completed()

        assertEquals(2, stages.size)
        assertEquals(List(2) { SwapStageStatus.COMPLETED }, stages.map { it.status })
        assertEquals(formatter.preparing().map { it.title }, stages.map { it.title })
    }

    @Test
    fun `unavailable network metadata uses readable fallbacks without raw chain IDs`() {
        val formatter = mixedFormatter()
        val chainIds = setOf(source.chainId, hub.chainId, deposit.chainId, receive.chainId)

        val stages = formatter.preparing()

        stages.forEach { stage ->
            assertFalse(stage.title.isBlank())
            chainIds.forEach { chainId ->
                assertFalse(stage.title.contains(chainId))
                assertFalse(stage.subtitle.orEmpty().contains(chainId))
            }
        }
    }

    private fun mixedFormatter(): SwapExecutionPlanFormatter = formatter(
        segments = listOf(
            segment(assetIn = source, assetOut = hub),
            segment(assetIn = hub, assetOut = deposit),
            segment(assetIn = deposit, assetOut = receive),
        ),
        route = listOf(
            edge(assetIn = source, assetOut = intermediate, exchangeType = SwapExchangeType.HYDRATION),
            edge(assetIn = intermediate, assetOut = hub, exchangeType = SwapExchangeType.CROSS_CHAIN),
            edge(assetIn = hub, assetOut = deposit, exchangeType = SwapExchangeType.CROSS_CHAIN),
            edge(assetIn = deposit, assetOut = receive, exchangeType = SwapExchangeType.EXCHANGER_A),
        ),
    )

    private fun formatter(segments: List<SwapFeeSegmentPayload>, route: List<SwapRouteEdgePayload>): SwapExecutionPlanFormatter {
        val operationPayload = mock(SwapOperationPayload::class.java)
        val quote = mock(SwapQuotePayload::class.java)
        val fee = SwapFeePayload(
            segments = segments,
            intermediateFees = SwapFeeAmountPayload(asset = source, amount = BigInteger.ZERO),
            maxAdditionalDeduction = BigInteger.ZERO,
        )
        whenever(operationPayload.fee).thenReturn(fee)
        whenever(operationPayload.quote).thenReturn(quote)
        whenever(quote.route).thenReturn(route)
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap<String, Chain>()))
        return SwapExecutionPlanFormatter(
            operationPayload = operationPayload,
            chainRegistry = chainRegistry,
            resourceManager = resourceManager,
            stagesFormatter = stagesFormatter,
        )
    }

    private fun segment(assetIn: AssetPayload, assetOut: AssetPayload): SwapFeeSegmentPayload = SwapFeeSegmentPayload(
        assetIn = assetIn,
        assetOut = assetOut,
        submissionFee = SwapFeeAmountPayload(asset = assetIn, amount = BigInteger.ONE),
        paidByAccount = emptyList(),
        paidFromAmount = emptyList(),
        serviceCommission = null,
        displayComponents = emptyList(),
        amountIn = BigInteger.TEN,
        amountOut = BigInteger.TEN,
        amountOutMin = BigInteger.ONE,
    )

    private fun edge(assetIn: AssetPayload, assetOut: AssetPayload, exchangeType: SwapExchangeType): SwapRouteEdgePayload = SwapRouteEdgePayload(
        assetIn = assetIn,
        assetOut = assetOut,
        exchange = if (exchangeType == SwapExchangeType.EXCHANGER_A) {
            SwapRouteEdgePayload.Exchange.ExchangerA(payAssetId = 31, receiveAssetId = 47)
        } else {
            SwapRouteEdgePayload.Exchange.OnChain(exchangeType)
        },
        pool = null,
        quotedAmount = BigInteger.TEN,
        quote = BigInteger.TEN,
    )
}
