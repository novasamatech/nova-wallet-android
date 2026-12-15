package io.novafoundation.nova.core_db.model

data class SwapStepExecutionLocal(
    val sessionId: String,
    val confirmedFees: List<SwapFeeLocal>,
    val chainId: String,
    val createdAt: Long,
    val state: State,
    val amountInPlanks: String,
    val estimatedAmountOutPlanks: String,
    val limitInPlanks: String,
    val specifiedIn: Boolean,
    val signedHash: String?,
    val blockHash: String?,
    val receivedAmountInPlanks: String?,
    val executingAccount: String?,
    val signingAccount: String?,
    val executionType: ExecutionType?,
    val actualSpentAmountInPlanks: String? = null,
    val destinationChainId: String? = null,
    val nextDestinationBlock: String? = null,
    val messageId: String? = null,
    val destinationBlockHash: String? = null,
) {

    enum class ExecutionType { IMMEDIATE, DELAYED }

    enum class State {
        SIGNING, NOT_SUBMITTED, SUBMISSION_UNKNOWN, AWAITING_EXECUTION, ORIGIN_EXECUTED, FAILED, COMPLETED, DELIVERY_FAILED
    }
}
