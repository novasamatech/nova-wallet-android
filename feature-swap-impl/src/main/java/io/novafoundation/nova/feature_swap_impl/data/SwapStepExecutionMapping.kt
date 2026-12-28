package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution

fun mapSwapStepExecutionStateToLocal(state: SwapStepExecution.State): SwapStepExecutionLocal.State = when (state) {
    SwapStepExecution.State.Signing -> SwapStepExecutionLocal.State.SIGNING
    SwapStepExecution.State.NotSubmitted -> SwapStepExecutionLocal.State.NOT_SUBMITTED
    SwapStepExecution.State.SubmissionUnknown -> SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN
    SwapStepExecution.State.AwaitingExecution -> SwapStepExecutionLocal.State.AWAITING_EXECUTION
    SwapStepExecution.State.OriginExecuted -> SwapStepExecutionLocal.State.ORIGIN_EXECUTED
    SwapStepExecution.State.Failed -> SwapStepExecutionLocal.State.FAILED
    SwapStepExecution.State.DeliveryFailed -> SwapStepExecutionLocal.State.DELIVERY_FAILED
    is SwapStepExecution.State.Completed -> SwapStepExecutionLocal.State.COMPLETED
}

@Throws(IllegalStateException::class)
fun mapSwapStepExecutionFromLocal(execution: SwapStepExecutionLocal): SwapStepExecution {
    val state = when (execution.state) {
        SwapStepExecutionLocal.State.SIGNING -> SwapStepExecution.State.Signing
        SwapStepExecutionLocal.State.NOT_SUBMITTED -> SwapStepExecution.State.NotSubmitted
        SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN -> SwapStepExecution.State.SubmissionUnknown
        SwapStepExecutionLocal.State.AWAITING_EXECUTION -> SwapStepExecution.State.AwaitingExecution
        SwapStepExecutionLocal.State.ORIGIN_EXECUTED -> SwapStepExecution.State.OriginExecuted
        SwapStepExecutionLocal.State.FAILED -> SwapStepExecution.State.Failed
        SwapStepExecutionLocal.State.DELIVERY_FAILED -> SwapStepExecution.State.DeliveryFailed
        SwapStepExecutionLocal.State.COMPLETED -> SwapStepExecution.State.Completed(checkNotNull(execution.receivedAmountInPlanks).toBigInteger())
    }
    return SwapStepExecution(
        chainId = execution.chainId,
        createdAt = execution.createdAt,
        signedHash = execution.signedHash,
        blockHash = execution.blockHash,
        state = state,
        actualSpentAmountInPlanks = execution.actualSpentAmountInPlanks?.toBigInteger(),
        destinationChainId = execution.destinationChainId,
        destinationBlockHash = execution.destinationBlockHash,
    )
}
