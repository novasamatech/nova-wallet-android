package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status

internal fun resolveSwapHistoryStatus(
    stepStatuses: List<Status>,
    onChainStatuses: List<Status>,
    lastStepHasOrderAttempt: Boolean,
): Status {
    val lastStatus = stepStatuses.last()
    if (stepStatuses.dropLast(1).all { it == Status.COMPLETED } && lastStepHasOrderAttempt) return lastStatus

    val remaining = stepStatuses.dropWhile { it == Status.COMPLETED }
    return when {
        remaining.isEmpty() -> Status.COMPLETED
        remaining.size < stepStatuses.size && remaining.all { it == Status.NOT_STARTED } -> Status.PARTIALLY_COMPLETED
        onChainStatuses.any { it == Status.FAILED } -> Status.FAILED
        onChainStatuses.any { it == Status.UNKNOWN } -> Status.UNKNOWN
        onChainStatuses.all { it == Status.NOT_STARTED } -> Status.NOT_STARTED
        else -> Status.PENDING
    }
}

internal val Status.isActive: Boolean
    get() = when (this) {
        Status.PENDING, Status.PARTIALLY_COMPLETED, Status.ON_HOLD, Status.UNKNOWN -> true
        Status.NOT_STARTED, Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED -> false
    }
