package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import io.novafoundation.nova.feature_swap_impl.domain.interactor.toSwapFailure
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Transaction
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withTransaction
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withFailure
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withRecovered
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import java.math.BigInteger
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull

class SwapExecutionOutcomeTest {

    private val step = mock(SwapProgressStep::class.java)

    private val receipt = SwapSubmittedTransaction(chainId = "origin", hash = "hash", failedOnChain = false)

    private val checkpoint = SwapExecutionSavedState(status = Status.RUNNING)

    @Test
    fun `timeout without receipt cannot offer retry as a proven failure`() = runTest {
        val saved = saveFailure(IOException("connection lost"))

        assertEquals(Status.RUNNING, saved.status)
        assertNull(saved.transactionHash)
    }

    @Test
    fun `successful origin receipt does not prove failed cross chain delivery`() = runTest {
        val saved = saveFailure(IOException("arrival unavailable"), receipt)

        assertEquals(Status.RUNNING, saved.status)
        assertEquals(receipt.hash, saved.transactionHash)
    }

    @Test
    fun `a confirmed destination failure is distinct from retryable origin failure`() = runTest {
        val saved = saveFailure(CrossChainDeliveryFailedException(), receipt)

        assertEquals(Status.DELIVERY_FAILED, saved.status)
        assertEquals(receipt.chainId, saved.transactionChainId)
    }

    @Test
    fun `failed chain receipt allows returning the failed step to the form`() = runTest {
        val saved = saveFailure(IllegalStateException(), receipt.copy(failedOnChain = true))

        assertEquals(Status.FAILED, saved.status)
        assertEquals(receipt.hash, saved.transactionHash)
    }

    @Test
    fun `cancelled signing and failed simulation are known not to have submitted`() = runTest {
        val cancelled = saveFailure(SigningCancelledException())
        val simulation = saveFailure(SwapOperationSubmissionException.SimulationFailed())

        assertEquals(Status.FAILED, cancelled.status)
        assertEquals(Status.FAILED, simulation.status)
    }

    @Test
    fun `a local signing error after the hash was recorded cannot enable retry`() = runTest {
        val saved = saveFailure(SigningCancelledException(), receipt)

        assertEquals(Status.RUNNING, saved.status)
        assertEquals(receipt.hash, saved.transactionHash)
    }

    @Test
    fun `starting the next step clears the previous transaction and outcome`() {
        val tracked = checkpoint.withTransaction(Transaction.Tracked(step = step, transaction = receipt))
        val nextStep = mock(SwapProgressStep::class.java)
        whenever(nextStep.index).thenReturn(1)

        val next = tracked.withTransaction(Transaction.Started(nextStep))

        assertEquals(receipt.hash, tracked.transactionHash)
        assertEquals(1, next.stepIndex)
        assertEquals(Status.RUNNING, next.status)
        assertNull(next.transactionChainId)
        assertNull(next.transactionHash)
        assertNull(next.reason)
    }

    @Test
    fun `recovered outcomes retain transaction identity and only an applicable saved reason`() {
        val execution = SwapStepExecution(
            chainId = "origin",
            createdAt = 12,
            signedHash = "recovered-hash",
            blockHash = "block",
            state = SwapStepExecution.State.Failed,
        )
        val saved = SwapExecutionSavedState(
            status = Status.FAILED,
            stepIndex = 1,
            at = 42,
            reason = "Decoded dispatch failure",
            transactionChainId = execution.chainId,
            transactionHash = execution.signedHash,
        )
        val rejected = SwapExecutionProgress.Recovered.Rejected(stepIndex = 1, execution = execution)
        assertEquals(saved, saved.withRecovered(rejected))
        assertNull(saved.copy(transactionHash = "different").withRecovered(rejected).reason)
        assertNull(saved.copy(stepIndex = 0).withRecovered(rejected).reason)

        val delivered = execution.copy(state = SwapStepExecution.State.DeliveryFailed)
        val recovery = saved.withRecovered(SwapExecutionProgress.Recovered.DeliveryFailed(stepIndex = 1, execution = delivered))
        assertEquals(Status.DELIVERY_FAILED, recovery.status)
        assertEquals(42L, recovery.at)
        assertEquals(execution.signedHash, recovery.transactionHash)
        assertNull(recovery.reason)

        val completed = execution.copy(state = SwapStepExecution.State.Completed(BigInteger.TEN))
        assertEquals(Status.COMPLETED, saved.withRecovered(SwapExecutionProgress.Recovered.Completed(stepIndex = 1, execution = completed)).status)
    }

    private suspend fun saveFailure(error: Throwable, transaction: SwapSubmittedTransaction? = null): SwapExecutionSavedState {
        val update = SwapExecutionProgress.TransactionFailed(
            step = step,
            transaction = transaction,
            failure = error.toSwapFailure(transaction)
        )
        return checkpoint.withFailure(update, message = "Failure")
    }
}
