package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

class SwapExecutionOutcomeTest {

    private val step = mock(SwapProgressStep::class.java)

    private val receipt = SwapSubmittedTransaction(chainId = "origin", hash = "hash", failedOnChain = false)

    @Test
    fun `timeout without receipt cannot offer retry as a proven failure`() {
        val failure = SwapProgress.Failure(error = IOException("connection lost"), attemptedStep = step)
        assertEquals(Status.RUNNING, failure.checkpointStatus())
    }

    @Test
    fun `successful origin receipt does not prove failed cross chain delivery`() {
        val failure = SwapProgress.Failure(error = IOException("arrival unavailable"), attemptedStep = step, transaction = receipt)
        assertEquals(Status.RUNNING, failure.checkpointStatus())
    }

    @Test
    fun `a confirmed destination failure is distinct from retryable origin failure`() {
        val failure = SwapProgress.Failure(error = CrossChainDeliveryFailedException(), attemptedStep = step, transaction = receipt)
        assertEquals(Status.DELIVERY_FAILED, failure.checkpointStatus())
    }

    @Test
    fun `failed chain receipt allows returning the failed step to the form`() {
        val failure = SwapProgress.Failure(error = IllegalStateException(), attemptedStep = step, transaction = receipt.copy(failedOnChain = true))
        assertEquals(Status.FAILED, failure.checkpointStatus())
    }

    @Test
    fun `cancelled signing and failed simulation are known not to have submitted`() {
        val cancelled = SwapProgress.Failure(error = SigningCancelledException(), attemptedStep = step)
        val simulation = SwapProgress.Failure(error = SwapOperationSubmissionException.SimulationFailed(), attemptedStep = step)
        assertEquals(Status.FAILED, cancelled.checkpointStatus())
        assertEquals(Status.FAILED, simulation.checkpointStatus())
    }
}
