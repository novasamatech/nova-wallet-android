package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.data.network.runtime.binding.DispatchError
import io.novafoundation.nova.common.utils.rethrowIfCancelled
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result as SwapResult
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction

internal fun Throwable.isDepositRestriction(): Boolean {
    return this is SwapRegionUnavailableException || this is WatchOnlySwapOrderException || this is DelayedSwapDepositException
}

/** Once a hash is recorded, a local error cannot prove that the transaction was never submitted. */
internal suspend fun Throwable.toSwapFailure(transaction: SwapSubmittedTransaction? = null): SwapResult.Failed {
    rethrowIfCancelled()
    val stage = when {
        this is CrossChainDeliveryFailedException -> FailureStage.DELIVERY_FAILED
        transaction?.failedOnChain == true || this is DispatchError -> FailureStage.REJECTED
        transaction != null -> FailureStage.UNKNOWN
        this is SigningCancelledException || this is SwapOperationSubmissionException.SimulationFailed -> FailureStage.BEFORE_SUBMISSION
        isDepositRestriction() -> FailureStage.BEFORE_SUBMISSION
        else -> FailureStage.UNKNOWN
    }
    return SwapResult.Failed(error = this, stage = stage)
}
