package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigInteger

data class SwapStepExecution(
    val chainId: String,
    val createdAt: Long,
    val signedHash: String?,
    val blockHash: String?,
    val state: State,
    val actualSpentAmountInPlanks: BigInteger? = null,
    val destinationChainId: String? = null,
    val destinationBlockHash: String? = null,
) {

    sealed interface State {

        data object Signing : State

        data object NotSubmitted : State

        data object SubmissionUnknown : State

        data object AwaitingExecution : State

        data object OriginExecuted : State

        data object Failed : State

        // The origin already executed. A failed destination does not prove the funds were returned.
        data object DeliveryFailed : State

        data class Completed(val receivedAmountInPlanks: BigInteger) : State
    }
}
