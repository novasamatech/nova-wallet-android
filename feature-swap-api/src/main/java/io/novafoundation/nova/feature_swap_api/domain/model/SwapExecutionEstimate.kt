package io.novafoundation.nova.feature_swap_api.domain.model

import io.novafoundation.nova.common.utils.sum
import kotlin.time.Duration

sealed interface SwapExecutionEstimate {

    val atomicOperationsEstimates: List<Duration>

    val additionalBuffer: Duration

    class OnChain(
        override val atomicOperationsEstimates: List<Duration>,
        override val additionalBuffer: Duration,
    ) : SwapExecutionEstimate

    class External(
        override val atomicOperationsEstimates: List<Duration>,
        override val additionalBuffer: Duration,
        val depositTime: Duration?,
        val providerTime: ClosedRange<Duration>?,
    ) : SwapExecutionEstimate {

        fun totalTimeRange(): ClosedRange<Duration>? {
            val range = providerTime ?: return null
            val prefix = onChainTime()
            return (prefix + range.start)..(prefix + range.endInclusive)
        }
    }

    fun onChainTime(stepIndex: Int = 0): Duration = atomicOperationsEstimates.drop(stepIndex).sum() + additionalBuffer

    fun remainingTimeWhenExecuting(stepIndex: Int): Duration = when (this) {
        is OnChain -> onChainTime(stepIndex)
        is External -> onChainTime(stepIndex) + (depositTime ?: Duration.ZERO)
    }
}
