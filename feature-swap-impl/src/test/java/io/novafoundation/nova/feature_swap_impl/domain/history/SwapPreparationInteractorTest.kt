package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class SwapPreparationInteractorTest {

    private val historyRepository = mock(SwapHistoryRepository::class.java)

    private val interactor = SwapPreparationInteractor(historyRepository)

    private val assets = (0..2).map { id ->
        mock(Chain.Asset::class.java).also {
            whenever(it.chainId).thenReturn("chain")
            whenever(it.id).thenReturn(id)
            whenever(it.symbol).thenReturn(TokenSymbol("T$id"))
            whenever(it.precision).thenReturn(2.asPrecision())
        }
    }

    private val edges = (0..1).map { index ->
        val from = assets[index].fullId
        val to = assets[index + 1].fullId
        mock(SwapGraphEdge::class.java).also {
            whenever(it.from).thenReturn(from)
            whenever(it.to).thenReturn(to)
            whenever(it.exchangeType).thenReturn(SwapExchangeType.HYDRATION)
        }
    }

    private val quote = SwapQuote(
        ChainAssetWithAmount(assets.first(), BigInteger.valueOf(1000)),
        ChainAssetWithAmount(assets.last(), BigInteger.valueOf(2000)),
        Fraction.ZERO,
        QuotedPath(
            SwapDirection.SPECIFIED_OUT,
            edges.map { QuotedEdge(BigInteger.valueOf(2000), BigInteger.valueOf(1000), it) },
            PathRoughFeeEstimation.zero(),
            netAmountOut = BigInteger.valueOf(2000),
            requestedAmount = BigInteger.valueOf(2000),
        ),
        null,
        SwapDirection.SPECIFIED_OUT,
        BigInteger.valueOf(2000),
    )

    private val fee = mock(SwapFee::class.java)

    private suspend fun captureBatch(): List<CreateSwapHistoryEntryParams> {
        val route = edges.map { it.routeId() }
        val assetIn = assets.first().fullId
        val assetOut = assets.last().fullId
        val operation = mock(AtomicSwapOperation::class.java)
        whenever(operation.assetIn).thenReturn(assetIn)
        whenever(operation.assetOut).thenReturn(assetOut)
        val origin = SubmissionOrigin.singleOrigin(byteArrayOf(7))
        val submissionFee = SubstrateFee(amount = BigInteger.ONE, submissionOrigin = origin, asset = assets.first())
        val segmentFee = SubmissionOnlyAtomicSwapOperationFee(submissionFee)
        val netFlow = SwapFee.SwapSegment.SegmentNetFlow(
            amountIn = BigInteger.valueOf(1000),
            amountOut = BigInteger.valueOf(1990),
            amountOutMin = BigInteger.valueOf(1950),
        )
        whenever(fee.route).thenReturn(route)
        whenever(fee.segments).thenReturn(listOf(SwapFee.SwapSegment(fee = segmentFee, operation = operation, netFlow = netFlow)))
        whenever(historyRepository.steps(7, "swap")).thenReturn(emptyList())
        val snapshots = mutableListOf<CreateSwapHistoryEntryParams>()
        doAnswer {
            snapshots += it.getArgument<CreateSwapHistoryEntryParams>(0)
            null
        }.`when`(historyRepository).save(any())
        return snapshots
    }

    @Test
    fun `confirmation persists every edge of a batch with immutable identity and original exact-out terms`() = runTest {
        val snapshots = captureBatch()
        interactor.prepare("swap", 7, quote, fee, Fraction.ZERO)
        val first = snapshots.single()
        whenever(historyRepository.steps(7, "swap")).thenReturn(first.steps)
        interactor.prepare("swap", 7, quote, fee, Fraction.ZERO)

        assertEquals(listOf("0", "1"), first.steps.map { it.id })
        assertEquals(listOf(0, 0), first.steps.map { it.segmentIndex })
        assertEquals(listOf(0, 1), first.steps.map { it.position })
        assertEquals(BigDecimal("20.00"), first.requestedAmount)
        assertEquals(BigDecimal("19.90"), first.estimatedAmountOut)
        assertEquals(SwapDirection.SPECIFIED_OUT, first.direction)
        assertEquals(listOf(BigInteger.valueOf(1000), null), first.steps.map { it.estimatedAmountInPlanks })
        assertEquals(listOf(null, BigInteger.valueOf(1990)), first.steps.map { it.estimatedAmountOutPlanks })
        assertEquals(first.steps, snapshots.last().steps)
        assertEquals(first.id, snapshots.last().id)

        val segment = fee.segments.single()
        val changedNetFlow = SwapFee.SwapSegment.SegmentNetFlow(
            amountIn = BigInteger.valueOf(1100),
            amountOut = BigInteger.valueOf(2100),
            amountOutMin = segment.netFlow.amountOutMin,
        )
        whenever(fee.segments).thenReturn(listOf(segment.copy(netFlow = changedNetFlow)))
        interactor.prepare("swap", 7, quote, fee, Fraction.ZERO)
        assertEquals(first.steps, snapshots.last().steps)

        val withoutEstimates = first.steps.map { it.copy(estimatedAmountInPlanks = null, estimatedAmountOutPlanks = null) }
        whenever(historyRepository.steps(7, "swap")).thenReturn(withoutEstimates)
        interactor.prepare("swap", 7, quote, fee, Fraction.ZERO)
        assertEquals(withoutEstimates, snapshots.last().steps)

        val changedRoute = withoutEstimates.map { it.copy(poolId = "another-pool") }
        whenever(historyRepository.steps(7, "swap")).thenReturn(changedRoute)
        val rejected = runCatching { interactor.prepare("swap", 7, quote, fee, Fraction.ZERO) }
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
        assertEquals(4, snapshots.size)
    }

    @Test
    fun `history saves the edited confirmed requested amount for either input side`() = runTest {
        val snapshots = captureBatch()
        for (direction in SwapDirection.entries) {
            val reviewed = quote.copy(direction = direction, requestedAmount = 1000.toBigInteger())
            val edited = reviewed.copy(requestedAmount = 800.toBigInteger())
            interactor.prepare(swapId = "swap", metaAccountId = 7, quote = edited, fee = fee, slippage = Fraction.ZERO)

            assertEquals(BigDecimal("8.00"), snapshots.last().requestedAmount)
            assertEquals(direction, snapshots.last().direction)
        }
    }

    @Test
    fun `fee for another route is rejected before writing history`() = runTest {
        whenever(fee.route).thenReturn(emptyList())

        assertTrue(runCatching { interactor.prepare("swap", 7, quote, fee, Fraction.ZERO) }.exceptionOrNull() is IllegalArgumentException)
        verifyNoInteractions(historyRepository)
    }
}
