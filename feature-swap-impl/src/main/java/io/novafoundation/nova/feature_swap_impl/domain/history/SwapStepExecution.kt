package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigInteger
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch

private val DELAYED_RESULT_TIMEOUT = 1.hours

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

    internal val historyStatus: Status
        get() = when (state) {
            State.NotSubmitted -> Status.NOT_STARTED
            State.Signing, State.AwaitingExecution, State.OriginExecuted -> Status.PENDING
            State.SubmissionUnknown -> Status.UNKNOWN
            State.Failed, State.DeliveryFailed -> Status.FAILED
            is State.Completed -> Status.COMPLETED
        }

    /** Other signers execute a delayed swap in a transaction the app does not follow, so its result never arrives here. */
    internal fun hasUnknownResult(now: Long): Boolean {
        return state == State.AwaitingExecution && (now - createdAt).milliseconds >= DELAYED_RESULT_TIMEOUT
    }

    internal val needsOriginLookup: Boolean
        get() = signedHash != null && (state == State.SubmissionUnknown || state == State.OriginExecuted)

    internal val needsRecovery: Boolean
        get() = state == State.Signing || needsOriginLookup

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

internal fun ExtrinsicDispatch.toSwapStepState(executionType: CallExecutionType): SwapStepExecution.State = when (this) {
    is ExtrinsicDispatch.Ok -> when (executionType) {
        CallExecutionType.IMMEDIATE -> SwapStepExecution.State.OriginExecuted
        CallExecutionType.DELAYED -> SwapStepExecution.State.AwaitingExecution
    }
    is ExtrinsicDispatch.Failed -> SwapStepExecution.State.Failed
    ExtrinsicDispatch.Unknown -> SwapStepExecution.State.SubmissionUnknown
}
