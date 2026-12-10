package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigInteger

data class SwapStepExecution(
    val chainId: String,
    val createdAt: Long,
    val signedHash: String?,
    val blockHash: String?,
    val state: State,
) {

    sealed interface State {

        data object Signing : State

        data object NotSubmitted : State

        data object SubmissionUnknown : State

        data object AwaitingExecution : State

        data object OriginExecuted : State

        data object Failed : State

        data class Completed(val receivedAmountInPlanks: BigInteger) : State
    }
}
