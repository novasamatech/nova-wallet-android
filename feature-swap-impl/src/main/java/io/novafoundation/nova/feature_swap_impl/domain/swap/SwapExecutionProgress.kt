package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import java.math.BigDecimal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction

sealed interface SwapExecutionProgress {

    sealed interface Transaction : SwapExecutionProgress {

        val step: SwapProgressStep

        class Started(override val step: SwapProgressStep) : Transaction

        class Tracked(override val step: SwapProgressStep, val transaction: SwapSubmittedTransaction) : Transaction
    }

    class TransactionFailed(
        val step: SwapProgressStep,
        val transaction: SwapSubmittedTransaction?,
        val failure: Result.Failed,
    ) : SwapExecutionProgress

    class Order(val record: SwapHistoryRecord, val estimatedDepositMillis: Long? = null) : SwapExecutionProgress {

        val execution = requireNotNull(record.externalExecution)
    }

    class Remaining(val route: SwapRemainingRoute.Available, val reason: Reason) : SwapExecutionProgress {

        val id = route.record.id

        enum class Reason { REVIEW, CREATION_UNKNOWN, REGION, BELOW_MINIMUM, ABOVE_MAXIMUM, UNAVAILABLE }
    }

    data class ReviewOrder(val id: SwapHistoryItemId, val reason: Reason) : SwapExecutionProgress {

        enum class Reason { CREATION_UNKNOWN, UNPAID }
    }

    data object OrderMissing : SwapExecutionProgress

    data object RestoreCheckpoint : SwapExecutionProgress

    enum class Deposit : SwapExecutionProgress {
        PREPARING, AWAITING_CONFIRMATION, SIGNING, BLOCKED
    }

    class OutsideLimits(val payAmount: BigDecimal, val receiveAmount: BigDecimal) : SwapExecutionProgress

    sealed interface Result : SwapExecutionProgress {

        data object Completed : Result

        class Submitted(val result: SwapSubmissionResult) : Result

        class Failed(val error: Throwable, val stage: FailureStage) : Result

        enum class FailureStage { BEFORE_SUBMISSION, REJECTED, DELIVERY_FAILED, UNKNOWN }
    }
}
