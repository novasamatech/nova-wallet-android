package io.novafoundation.nova.core_db.model

data class SwapStepStatusJoin(
    val swapId: String,
    val position: Int,
    val type: SwapStepLocal.Type,
    val executionState: SwapStepExecutionLocal.State?,
    val orderAttemptId: String?,
    val createdOrderId: String?,
    val blockReason: ExchangerAOrderLocal.BlockReason?,
    val submissionState: ExchangerAOrderLocal.Submission.State?,
    val providerState: ExchangerAOrderStatusLocal.State?,
    val depositClosed: Boolean?,
)
