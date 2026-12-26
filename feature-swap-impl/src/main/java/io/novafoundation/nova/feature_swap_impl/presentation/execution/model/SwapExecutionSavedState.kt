package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Transaction

@Parcelize
data class SwapExecutionSavedState(
    val status: Status,
    val stepIndex: Int = 0,
    val at: Long = System.currentTimeMillis(),
    val reason: String? = null,
    val transactionChainId: String? = null,
    val transactionHash: String? = null,
    val depositStartedAt: Long? = null,
) : Parcelable {

    enum class Status { NEW, RUNNING, COMPLETED, FAILED, DELIVERY_FAILED }
}

internal fun SwapExecutionSavedState.withTransaction(update: Transaction): SwapExecutionSavedState {
    return when (update) {
        is Transaction.Started -> SwapExecutionSavedState(status = Status.RUNNING, stepIndex = update.step.index)
        is Transaction.Tracked -> copy(
            stepIndex = update.step.index,
            transactionChainId = update.transaction.chainId,
            transactionHash = update.transaction.hash
        )
    }
}

internal fun SwapExecutionSavedState.withFailure(update: SwapExecutionProgress.TransactionFailed, message: String): SwapExecutionSavedState {
    val status = when (update.failure.stage) {
        FailureStage.BEFORE_SUBMISSION, FailureStage.REJECTED -> Status.FAILED
        FailureStage.DELIVERY_FAILED -> Status.DELIVERY_FAILED
        FailureStage.UNKNOWN -> Status.RUNNING
    }
    return copy(
        status = status,
        stepIndex = update.step.index,
        at = System.currentTimeMillis(),
        reason = message,
        transactionChainId = update.transaction?.chainId,
        transactionHash = update.transaction?.hash
    )
}

internal fun SwapExecutionSavedState.withRecovered(update: SwapExecutionProgress.Recovered): SwapExecutionSavedState {
    val recoveredStatus = when (update) {
        is SwapExecutionProgress.Recovered.Completed -> Status.COMPLETED
        is SwapExecutionProgress.Recovered.Rejected -> Status.FAILED
        is SwapExecutionProgress.Recovered.DeliveryFailed -> Status.DELIVERY_FAILED
    }
    val sameTransaction = stepIndex == update.stepIndex && transactionChainId == update.execution.chainId &&
        transactionHash == update.execution.signedHash
    return copy(
        status = recoveredStatus,
        stepIndex = update.stepIndex,
        reason = reason.takeIf { sameTransaction && status == recoveredStatus },
        transactionChainId = update.execution.chainId,
        transactionHash = update.execution.signedHash,
    )
}
