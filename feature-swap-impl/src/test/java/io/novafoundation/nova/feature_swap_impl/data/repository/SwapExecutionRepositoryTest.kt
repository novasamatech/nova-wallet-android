package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

class SwapExecutionRepositoryTest {

    private val swapSource = mock(SwapSource::class.java)

    private val historyMapper = mock(SwapTransactionHistoryMapper::class.java)

    private val repository = SwapExecutionRepository(swapSource = swapSource, transactionHistoryMapper = historyMapper)

    private val operation = mock(AtomicSwapOperation::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val hierarchy = mock(SubmissionHierarchy::class.java)

    private val origin = SubmissionOrigin.singleOrigin(byteArrayOf(1))

    private val fee = SubmissionOnlyAtomicSwapOperationFee(SubstrateFee(amount = BigInteger.ONE, submissionOrigin = origin, asset = asset))

    private val segment = SwapFee.SwapSegment(
        fee = fee,
        operation = operation,
        netFlow = SwapFee.SwapSegment.SegmentNetFlow(amountIn = BigInteger.TEN, amountOut = BigInteger.TEN, amountOutMin = BigInteger.ONE),
    )

    private val limit = SwapLimit.SpecifiedIn(amountIn = BigInteger.TEN, amountOutQuote = BigInteger.TEN, amountOutMin = BigInteger.ONE)

    private val swap = SwapLocal(
        metaId = 7, id = "swap", amountIn = "10", estimatedAmountOut = "10", createdAt = 1,
        requestedAmount = "10", specifiedIn = true, slippage = 0.01, confirmedFees = emptyList(),
    )

    private val route = listOf(
        SwapRouteEdgeLocal(
            exchangeType = SwapExchangeTypeLocal.HYDRATION,
            assetIn = AssetAndChainId(chainId = "chain", assetId = 0),
            assetOut = AssetAndChainId(chainId = "chain", assetId = 1),
            poolId = null,
        )
    )

    private var step = SwapStepLocal(swapId = "swap", id = "0", position = 0, type = SwapStepLocal.Type.ON_CHAIN, route = route)

    @Before
    fun setup() = runTest {
        whenever(operation.assetIn).thenReturn(FullChainAssetId(chainId = "chain", assetId = 0))
        whenever(operation.assetOut).thenReturn(FullChainAssetId(chainId = "chain", assetId = 1))
        whenever(asset.chainId).thenReturn("chain")
        whenever(asset.id).thenReturn(0)
        whenever(swapSource.findSwap("swap")).thenAnswer { SwapWithDetails(swap = swap, steps = listOf(step), orderLinks = emptyList()) }
        whenever(swapSource.findStepBySession(any(), any())).thenAnswer { call ->
            step.takeIf { it.execution?.sessionId == call.getArgument<String>(1) }
        }
        doAnswer { call ->
            check(step == call.getArgument<SwapStepLocal>(0))
            step = call.getArgument(1)
            null
        }.`when`(swapSource).updateExecution(any(), any())
        doAnswer { call ->
            check(step == call.getArgument<SwapStepLocal>(0))
            step = call.getArgument(1)
            null
        }.`when`(swapSource).saveSubmission(any(), any(), any())
        whenever(historyMapper.pendingOperations(anyLong(), any(), any(), any())).thenReturn(emptyList())
    }

    @Test
    fun `retry before signing replaces execution and invalidates previous callbacks`() = runTest {
        val first = repository.start("swap", 7, 0, segment, limit)
        repository.record("swap", first, SwapStepExecution.State.NotSubmitted)
        val second = repository.start("swap", 7, 0, segment, limit)

        assertNotEquals(first, second)
        assertEquals(second, step.execution?.sessionId)
        assertTrue(runCatching { repository.record("swap", first, SwapStepExecution.State.NotSubmitted) }.isFailure)
        assertTrue(runCatching { repository.recordSubmission("swap", first, segment, limit, submission()) }.isFailure)
        assertEquals(second, step.execution?.sessionId)
        assertEquals(1, swapSource.findSwap("swap")!!.steps.size)
    }

    @Test
    fun `unknown and failed transactions cannot be overwritten by another execution`() = runTest {
        val sessionId = repository.start("swap", 7, 0, segment, limit)
        repository.recordSubmission("swap", sessionId, segment, limit, submission())
        assertTrue(runCatching { repository.start("swap", 7, 0, segment, limit) }.isFailure)
        assertTrue(runCatching { repository.record("swap", sessionId, SwapStepExecution.State.NotSubmitted) }.isFailure)
        repository.record("swap", sessionId, SwapStepExecution.State.Failed, hash = "hash")
        assertTrue(runCatching { repository.start("swap", 7, 0, segment, limit) }.isFailure)
        assertEquals("hash", step.execution?.signedHash)
    }

    @Test
    fun `wallet and route mismatch prevent execution`() = runTest {
        assertTrue(runCatching { repository.start("swap", 8, 0, segment, limit) }.isFailure)
        whenever(operation.assetOut).thenReturn(FullChainAssetId(chainId = "other", assetId = 1))
        assertTrue(runCatching { repository.start("swap", 7, 0, segment, limit) }.isFailure)
        assertEquals(null, step.execution)
    }

    @Test
    fun `same destination checkpoint is idempotent and cannot move its cursor backwards`() = runTest {
        val sessionId = repository.start("swap", 7, 0, segment, limit)
        val tracking = CrossChainTransferTracking(
            destinationChainId = "chain",
            nextBlock = BigInteger.TEN,
            messageId = "message",
        )
        repository.recordCrossChainTracking("swap", sessionId, tracking)
        repository.recordCrossChainTracking("swap", sessionId, tracking)
        repository.recordCrossChainTracking("swap", sessionId, tracking.copy(nextBlock = BigInteger.ONE))
        assertEquals("10", step.execution?.nextDestinationBlock)
        verify(swapSource, times(2)).updateExecution(any(), any())
    }

    @Test
    fun `live delivery failure stores the destination block and cannot revert to pending`() = runTest {
        val sessionId = repository.start("swap", 7, 0, segment, limit)
        repository.recordSubmission("swap", sessionId, segment, limit, submission())
        repository.record("swap", sessionId, SwapStepExecution.State.OriginExecuted)
        val tracking = CrossChainTransferTracking(
            destinationChainId = "chain",
            nextBlock = BigInteger.TEN,
            messageId = "message",
            arrival = CrossChainTransferArrival.Failed(blockHash = "failed-block"),
        )

        repository.recordCrossChainTracking("swap", sessionId, tracking)

        assertEquals(SwapStepExecutionLocal.State.DELIVERY_FAILED, step.execution?.state)
        assertEquals("failed-block", step.execution?.destinationBlockHash)
        assertEquals("10", step.execution?.actualSpentAmountInPlanks)
        assertTrue(runCatching { repository.record("swap", sessionId, SwapStepExecution.State.OriginExecuted) }.isFailure)
    }

    @Test
    fun `actual spent input is stored separately from its quote and completed state cannot regress`() = runTest {
        val sessionId = repository.start("swap", 7, 0, segment, limit)
        repository.recordSubmission("swap", sessionId, segment, limit, submission())
        repository.record(
            swapId = "swap",
            sessionId = sessionId,
            state = SwapStepExecution.State.Completed(BigInteger.TEN),
            actualSpentAmountInPlanks = BigInteger.valueOf(8),
        )
        assertEquals("8", step.execution?.actualSpentAmountInPlanks)
        assertEquals("10", step.execution?.amountInPlanks)
        assertTrue(runCatching { repository.record("swap", sessionId, SwapStepExecution.State.SubmissionUnknown) }.isFailure)
    }

    @Test
    fun `live journal owns its session until explicitly released`() = runTest {
        val sessionId = repository.start("swap", 7, 0, segment, limit)
        assertTrue(repository.isActive(sessionId))
        repository.release(sessionId)
        assertEquals(false, repository.isActive(sessionId))
    }

    private fun submission() = ExtrinsicSubmission.Substrate(
        hash = "hash",
        submissionOrigin = origin,
        callExecutionType = CallExecutionType.IMMEDIATE,
        submissionHierarchy = hierarchy,
    )
}
