package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_impl.data.SwapFinalitySource
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions

class SwapExecutionJournalFactoryTest {

    private val executionRepository = mock(SwapExecutionRepository::class.java)

    private val finalitySource = mock(SwapFinalitySource::class.java)

    private val factory = SwapExecutionJournalFactory(executionRepository = executionRepository, finalitySource = finalitySource)

    private val segment = mock(SwapFee.SwapSegment::class.java)

    private val operation = mock(AtomicSwapOperation::class.java)

    private val limit = SwapLimit.SpecifiedIn(BigInteger.TEN, BigInteger.TEN, BigInteger.ONE)

    private val hierarchy = mock(SubmissionHierarchy::class.java)

    @Before
    fun setUp() {
        whenever(segment.operation).thenReturn(operation)
        whenever(operation.assetIn).thenReturn(FullChainAssetId(chainId = "origin", assetId = 0))
        whenever(operation.assetOut).thenReturn(FullChainAssetId(chainId = "origin", assetId = 1))
    }

    @Test
    fun `a reorganized XCM inclusion retains the hash and block without confirming the origin`() = runTest {
        whenever(operation.assetOut).thenReturn(FullChainAssetId(chainId = "destination", assetId = 1))
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val failure = IOException("Reorganized inclusion")
        whenever(finalitySource.awaitFinalized("origin", "block")).thenThrow(failure)
        val journal = factory.create("swap", 7).start(0, segment, limit)
        val signed = submission(CallExecutionType.IMMEDIATE)
        journal.beforeBroadcast(signed)

        val result = runCatching { journal.executed(receipt()) }
        journal.interrupted()

        assertSame(failure, result.exceptionOrNull())
        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).recordSubmission("swap", "attempt", segment, limit, signed)
        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.SubmissionUnknown, "hash", "block")
        verify(executionRepository).release("attempt")
        verifyNoMoreInteractions(executionRepository)
    }

    @Test
    fun `a mixed route confirms its local trade only after finality`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7, requireFinality = true).start(0, segment, limit)
        journal.beforeBroadcast(submission(CallExecutionType.IMMEDIATE))

        journal.executed(receipt())

        val order = inOrder(executionRepository, finalitySource)
        order.verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.SubmissionUnknown, "hash", "block")
        order.verify(finalitySource).awaitFinalized("origin", "block")
        order.verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.OriginExecuted, "hash", "block")
    }

    @Test
    fun `interruption before signing is recorded as not submitted`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)

        journal.interrupted()

        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.NotSubmitted)
        verify(executionRepository).release("attempt")
        verifyNoMoreInteractions(executionRepository)
    }

    @Test
    fun `interruption after signed hash cannot reset attempt to not submitted`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)
        val submission = submission(CallExecutionType.IMMEDIATE)

        journal.beforeBroadcast(submission)
        journal.interrupted()

        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).recordSubmission("swap", "attempt", segment, limit, submission)
        verify(executionRepository).release("attempt")
        verifyNoMoreInteractions(executionRepository)
    }

    @Test
    fun `successful multisig approval does not complete the swap step`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)
        journal.beforeBroadcast(submission(CallExecutionType.DELAYED))

        journal.executed(receipt())

        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.AwaitingExecution, "hash", "block")
    }

    @Test
    fun `origin execution remains distinct from final receive`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)
        val submission = submission(CallExecutionType.IMMEDIATE)
        journal.beforeBroadcast(submission)
        journal.executed(receipt())
        journal.interrupted()

        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).recordSubmission("swap", "attempt", segment, limit, submission)
        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.OriginExecuted, "hash", "block")
        verify(executionRepository).release("attempt")
        verifyNoMoreInteractions(executionRepository)
    }

    private fun receipt() = ExtrinsicExecutionResult(
        extrinsicHash = "hash",
        blockHash = "block",
        outcome = ExtrinsicDispatch.Ok(emptyList()),
        submissionHierarchy = hierarchy,
    )

    private fun submission(type: CallExecutionType) = ExtrinsicSubmission.Substrate(
        hash = "hash",
        submissionOrigin = SubmissionOrigin.singleOrigin(byteArrayOf(1)),
        callExecutionType = type,
        submissionHierarchy = hierarchy,
    )
}
