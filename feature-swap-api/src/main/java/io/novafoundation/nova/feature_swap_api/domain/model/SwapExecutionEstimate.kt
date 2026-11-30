package io.novafoundation.nova.feature_swap_api.domain.model

import io.novafoundation.nova.common.utils.sum
import kotlin.time.Duration

class SwapExecutionEstimate(
    val atomicOperationsEstimates: List<Duration>,
    val additionalBuffer: Duration,
    internal val terminalTime: ClosedRange<Duration>? = null
) {
    fun totalTimeRange(): ClosedRange<Duration>? {
        val terminal = terminalTime ?: return null
        val prefix = atomicOperationsEstimates.sum() + additionalBuffer
        return (prefix + terminal.start)..(prefix + terminal.endInclusive)
    }
}

fun SwapExecutionEstimate.totalTime(): Duration {
    return remainingTimeWhenExecuting(stepIndex = 0)
}

fun SwapExecutionEstimate.remainingTimeWhenExecuting(stepIndex: Int): Duration {
    val remainingTerminal = terminalTime?.endInclusive?.takeIf { stepIndex <= atomicOperationsEstimates.size } ?: Duration.ZERO
    return atomicOperationsEstimates.drop(stepIndex).sum() + remainingTerminal + additionalBuffer
}
