package io.novafoundation.nova.feature_swap_impl.presentation.history.filters

import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Route
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Status
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class SwapHistoryFiltersViewModel(
    payload: SwapHistoryFiltersCommunicator.Request,
    private val communicator: SwapHistoryFiltersCommunicator,
    private val router: SwapRouter,
) : BaseViewModel() {

    private val filters = MutableStateFlow(payload.filters)

    private var closed = false

    val state = filters.map { filters ->
        fun status(status: Status) = Toggle(checked = status in filters.statuses, enabled = filters.statuses.size > 1 || status !in filters.statuses)
        fun route(route: Route) = Toggle(checked = route in filters.routes, enabled = filters.routes.size > 1 || route !in filters.routes)
        Model(
            pending = status(Status.PENDING),
            completed = status(Status.COMPLETED),
            failedAndRefunded = status(Status.FAILED_AND_REFUNDED),
            onChain = route(Route.ON_CHAIN),
            changeNow = route(Route.CHANGE_NOW),
            resetEnabled = filters.isFiltered,
        )
    }

    fun statusChanged(status: Status, checked: Boolean) {
        if (!closed) filters.update { it.withStatus(status, checked) }
    }

    fun routeChanged(route: Route, checked: Boolean) {
        if (!closed) filters.update { it.withRoute(route, checked) }
    }

    fun resetClicked() {
        if (!closed) filters.value = SwapHistoryFilters()
    }

    fun applyClicked() {
        if (closed) return
        closed = true
        communicator.respond(SwapHistoryFiltersCommunicator.Response(filters = filters.value))
        router.back()
    }

    fun backClicked() {
        if (closed) return
        closed = true
        router.back()
    }

    class Toggle(val checked: Boolean, val enabled: Boolean)

    class Model(
        val pending: Toggle,
        val completed: Toggle,
        val failedAndRefunded: Toggle,
        val onChain: Toggle,
        val changeNow: Toggle,
        val resetEnabled: Boolean,
    )
}
