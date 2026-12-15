package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.data.network.runtime.binding.DispatchError
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException

/** A transport error alone cannot prove that a transaction failed to execute. */
internal fun SwapProgress.Failure.checkpointStatus(): Status = when {
    error is CrossChainDeliveryFailedException -> Status.DELIVERY_FAILED
    transaction?.failedOnChain == true || error is DispatchError -> Status.FAILED
    error is SwapOperationSubmissionException.SimulationFailed || error is SigningCancelledException -> Status.FAILED
    else -> Status.RUNNING
}
