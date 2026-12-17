package io.novafoundation.nova.feature_swap_impl.presentation.common

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_impl.R
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit

class SwapExecutionTimeFormatter @Inject constructor(
    private val resourceManager: ResourceManager
) {

    fun format(estimate: SwapExecutionEstimate?): String? = when (estimate) {
        is SwapExecutionEstimate.OnChain -> resourceManager.formatDuration(estimate.onChainTime(), estimated = true)
        is SwapExecutionEstimate.External -> estimate.totalTimeRange()?.let(::formatRange)
        null -> null
    }

    private fun formatRange(range: ClosedRange<Duration>): String {
        val min = range.start.inWholeMinutes
        val max = ceil(range.endInclusive.toDouble(DurationUnit.MINUTES)).toLong()

        return if (min == max) {
            resourceManager.getQuantityString(R.plurals.common_minutes_format, min.toInt(), min)
        } else {
            resourceManager.getString(R.string.swap_execution_time_range_minutes, min, max)
        }
    }
}
