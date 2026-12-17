package io.novafoundation.nova.app.root.navigation.navigators.swap

import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.NavStackInterScreenCommunicator
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator.Request
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator.Response
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersFragment

class SwapHistoryFiltersCommunicatorImpl(registry: NavigationHoldersRegistry) :
    SwapHistoryFiltersCommunicator,
    NavStackInterScreenCommunicator<Request, Response>(
        navigationHoldersRegistry = registry,
        responseKey = "swap.history.filters.response",
        requestKey = "swap.history.filters.request",
    ) {

    override fun openRequest(request: Request) {
        super.openRequest(request)
        navigationBuilder().action(R.id.action_open_swap_history_filters)
            .setArgs(SwapHistoryFiltersFragment.createPayload(request))
            .navigateInFirstAttachedContext()
    }
}
