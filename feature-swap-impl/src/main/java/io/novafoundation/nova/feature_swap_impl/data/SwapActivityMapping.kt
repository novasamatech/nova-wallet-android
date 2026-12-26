package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepStatusJoin
import io.novafoundation.nova.feature_swap_impl.data.exchanger.mapExternalSwapExecutionStatus
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.isActive
import io.novafoundation.nova.feature_swap_impl.domain.history.resolveSwapHistoryStatus
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus

internal fun List<SwapStepStatusJoin>.hasActiveSwap(excluding: Set<String> = emptySet()): Boolean {
    return groupBy { it.swapId }.any { (id, steps) -> id !in excluding && steps.isActiveSwap() }
}

internal fun List<SwapStepStatusJoin>.activeExchangeIds(): List<String> = groupBy { it.swapId }
    .filterValues { steps -> steps.any { it.type == SwapStepLocal.Type.EXCHANGER_A } && steps.isActiveSwap() }
    .keys.toList()

private fun List<SwapStepStatusJoin>.isActiveSwap(): Boolean {
    val ordered = sortedBy { it.position }
    val last = ordered.last()
    return resolveSwapHistoryStatus(
        stepStatuses = ordered.map { it.historyStatus() },
        onChainStatuses = ordered.filter { it.type == SwapStepLocal.Type.ON_CHAIN }.map { it.historyStatus() },
        lastStepHasOrderAttempt = last.type == SwapStepLocal.Type.EXCHANGER_A && last.orderAttemptId != null,
    ).isActive
}

private fun SwapStepStatusJoin.historyStatus(): Status = when (type) {
    SwapStepLocal.Type.ON_CHAIN -> when (executionState) {
        null, SwapStepExecutionLocal.State.NOT_SUBMITTED -> Status.NOT_STARTED
        SwapStepExecutionLocal.State.SIGNING, SwapStepExecutionLocal.State.AWAITING_EXECUTION,
        SwapStepExecutionLocal.State.ORIGIN_EXECUTED -> Status.PENDING
        SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN -> Status.UNKNOWN
        SwapStepExecutionLocal.State.FAILED, SwapStepExecutionLocal.State.DELIVERY_FAILED -> Status.FAILED
        SwapStepExecutionLocal.State.COMPLETED -> Status.COMPLETED
    }
    SwapStepLocal.Type.EXCHANGER_A -> when {
        orderAttemptId == null -> Status.NOT_STARTED
        // Creating and creation-unknown attempts are both active. Their transient owner is not needed for this query.
        createdOrderId == null -> Status.UNKNOWN
        else -> mapExternalSwapExecutionStatus(
            submission = submissionState,
            blockReason = blockReason,
            providerState = providerState,
            depositClosed = depositClosed,
        ).toHistoryStatus()
    }
}
