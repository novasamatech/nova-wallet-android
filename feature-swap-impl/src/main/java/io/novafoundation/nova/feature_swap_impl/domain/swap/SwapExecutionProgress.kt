package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import java.math.BigDecimal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount

sealed interface SwapExecutionProgress {

    class Transaction(val progress: SwapProgress) : SwapExecutionProgress

    class Order(val execution: ExternalSwapExecution, val estimatedDepositMillis: Long? = null) : SwapExecutionProgress

    class Remaining(val id: SwapHistoryItemId, val credit: ChainAssetIdWithAmount, val reason: Reason) : SwapExecutionProgress {

        enum class Reason { REVIEW, CREATION_UNKNOWN, REGION, BELOW_MINIMUM, ABOVE_MAXIMUM, UNAVAILABLE }
    }

    data class ReviewOrder(val id: SwapHistoryItemId, val reason: Reason) : SwapExecutionProgress {

        enum class Reason { CREATION_UNKNOWN, UNPAID }
    }

    data object OrderMissing : SwapExecutionProgress

    data object RestoreCheckpoint : SwapExecutionProgress

    enum class Deposit : SwapExecutionProgress {
        AWAITING_CONFIRMATION, SIGNING, BLOCKED
    }

    class OutsideLimits(val payAmount: BigDecimal, val receiveAmount: BigDecimal) : SwapExecutionProgress

    sealed interface Result : SwapExecutionProgress {

        data object Completed : Result

        class Submitted(val result: SwapSubmissionResult) : Result

        class Failed(val error: Throwable, val stage: FailureStage) : Result

        enum class FailureStage { BEFORE_SUBMISSION, REJECTED, DELIVERY_FAILED, UNKNOWN }
    }
}
