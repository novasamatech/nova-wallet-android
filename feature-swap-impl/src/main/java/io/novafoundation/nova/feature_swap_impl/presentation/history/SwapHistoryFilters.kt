package io.novafoundation.nova.feature_swap_impl.presentation.history

import android.os.Parcelable
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import kotlinx.parcelize.Parcelize

@Parcelize
data class SwapHistoryFilters(
    val statuses: Set<Status> = Status.entries.toSet(),
    val routes: Set<Route> = Route.entries.toSet(),
) : Parcelable {

    val isFiltered: Boolean
        get() = statuses.size != Status.entries.size || routes.size != Route.entries.size

    init {
        require(statuses.isNotEmpty())
        require(routes.isNotEmpty())
    }

    fun matches(record: SwapHistoryRecord): Boolean {
        val status = when {
            record.continuation is SwapContinuation.Available -> Status.PENDING
            else -> when (record.status) {
                SwapHistoryRecord.Status.COMPLETED -> Status.COMPLETED
                SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.REFUNDED, SwapHistoryRecord.Status.EXPIRED -> Status.FAILED_AND_REFUNDED
                SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PENDING, SwapHistoryRecord.Status.PARTIALLY_COMPLETED,
                SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> Status.PENDING
            }
        }
        val route = if (record.steps.any { it is SwapHistoryStep.ExchangerA }) Route.CHANGE_NOW else Route.ON_CHAIN
        return status in statuses && route in routes
    }

    fun withStatus(status: Status, checked: Boolean): SwapHistoryFilters {
        val updated = if (checked) statuses + status else statuses - status
        return if (updated.isEmpty()) this else copy(statuses = updated)
    }

    fun withRoute(route: Route, checked: Boolean): SwapHistoryFilters {
        val updated = if (checked) routes + route else routes - route
        return if (updated.isEmpty()) this else copy(routes = updated)
    }

    enum class Status { PENDING, COMPLETED, FAILED_AND_REFUNDED }

    enum class Route { ON_CHAIN, CHANGE_NOW }
}
