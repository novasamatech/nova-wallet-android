package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions

class SwapExecutionJournalFactoryTest {

    private val executionRepository = mock(SwapExecutionRepository::class.java)

    private val factory = SwapExecutionJournalFactory(executionRepository)

    private val segment = mock(SwapFee.SwapSegment::class.java)

    private val limit = SwapLimit.SpecifiedIn(BigInteger.TEN, BigInteger.TEN, BigInteger.ONE)

    private val hierarchy = mock(SubmissionHierarchy::class.java)

    @Test
    fun `interruption before signing is recorded as not submitted`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)

        journal.interrupted()

        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.NotSubmitted)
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
        verifyNoMoreInteractions(executionRepository)
    }

    @Test
    fun `successful multisig approval does not complete the swap step`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)
        journal.beforeBroadcast(submission(CallExecutionType.DELAYED))

        journal.executed(ExtrinsicExecutionResult("hash", "block", ExtrinsicDispatch.Ok(emptyList()), hierarchy))

        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.AwaitingExecution, "hash", "block")
    }

    @Test
    fun `origin execution remains distinct from final receive`() = runTest {
        whenever(executionRepository.start("swap", 7, 0, segment, limit)).thenReturn("attempt")
        val journal = factory.create("swap", 7).start(0, segment, limit)
        val submission = submission(CallExecutionType.IMMEDIATE)
        journal.beforeBroadcast(submission)
        journal.executed(ExtrinsicExecutionResult("hash", "block", ExtrinsicDispatch.Ok(emptyList()), hierarchy))
        journal.interrupted()

        verify(executionRepository).start("swap", 7, 0, segment, limit)
        verify(executionRepository).recordSubmission("swap", "attempt", segment, limit, submission)
        verify(executionRepository).record("swap", "attempt", SwapStepExecution.State.OriginExecuted, "hash", "block")
        verifyNoMoreInteractions(executionRepository)
    }

    private fun submission(type: CallExecutionType) = ExtrinsicSubmission(
        "hash",
        SubmissionOrigin.singleOrigin(byteArrayOf(1)),
        type,
        hierarchy
    )
}
