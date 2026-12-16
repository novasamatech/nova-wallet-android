package io.novafoundation.nova.app.root.navigation.navigators.swap

import androidx.lifecycle.asFlow
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsFragment
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsPayload
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onEach

import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationFragment
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionFragment
import io.novafoundation.nova.feature_swap_impl.presentation.route.SwapRouteFragment
import io.novafoundation.nova.feature_swap_impl.presentation.fee.SwapFeeFragment
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.navigators.BaseNavigator
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.app.root.navigation.navigators.Navigator
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

class SwapNavigator(
    private val navigationHoldersRegistry: NavigationHoldersRegistry,
    private val commonDelegate: Navigator
) : BaseNavigator(navigationHoldersRegistry), SwapRouter {

    override fun openSwapHistory() {
        navigationBuilder().action(R.id.action_open_swap_history)
            .navigateInFirstAttachedContext()
    }

    override fun openSwapHistoryDetails(id: SwapHistoryItemId) {
        navigationBuilder().action(R.id.action_open_swap_history_details)
            .setArgs(SwapHistoryDetailsFragment.createPayload(SwapHistoryDetailsPayload(id.swapId)))
            .navigateInFirstAttachedContext()
    }

    override fun showSwapInHistory(id: SwapHistoryItemId) {
        val controller = requireNotNull(navigationHoldersRegistry.firstAttachedNavController)
        if (controller.currentDestination?.id != R.id.swapExecutionFragment) return
        if (!controller.popBackStack()) return

        // Continuing a swap from its history entry leaves that entry directly below execution.
        if (controller.currentDestination?.id == R.id.swapHistoryDetailsFragment) return
        if (controller.currentDestination?.id != R.id.swapHistoryFragment) openSwapHistory()
        openSwapHistoryDetails(id)
    }

    override fun openSwapRoute(payload: SwapBreakdownPayload) {
        navigationBuilder().action(R.id.action_open_swapRouteFragment)
            .setArgs(SwapRouteFragment.createPayload(payload))
            .navigateInFirstAttachedContext()
    }

    override fun openSwapFee(payload: SwapBreakdownPayload) {
        navigationBuilder().action(R.id.action_open_swapFeeFragment)
            .setArgs(SwapFeeFragment.createPayload(payload))
            .navigateInFirstAttachedContext()
    }

    override fun openSwapExecution(payload: SwapOperationPayload) {
        navigationBuilder().action(R.id.action_swapConfirmationFragment_to_swapExecutionFragment)
            .setArgs(SwapExecutionFragment.createPayload(payload))
            .navigateInFirstAttachedContext()
    }

    override fun openAssetDetails(assetPayload: AssetPayload) {
        commonDelegate.openAssetDetails(assetPayload)
    }

    override fun openSwapConfirmation(payload: SwapOperationPayload) {
        navigationBuilder().action(R.id.action_open_swap_confirmation)
            .setArgs(SwapConfirmationFragment.createPayload(payload))
            .navigateInFirstAttachedContext()
    }

    override fun observeSwapRetries(): kotlinx.coroutines.flow.Flow<SwapSettingsPayload.RepeatOperation> {
        val savedState = requireNotNull(currentBackStackEntry).savedStateHandle
        return savedState.getLiveData<SwapSettingsPayload.RepeatOperation?>(RETRY_KEY)
            .asFlow()
            .filterNotNull()
            .onEach { savedState[RETRY_KEY] = null }
    }

    override fun openRetrySwap(payload: SwapSettingsPayload.RepeatOperation) {
        if (previousBackStackEntry?.destination?.id == R.id.swapHistoryDetailsFragment) return repeatFromHistory(payload)
        requireNotNull(previousBackStackEntry).savedStateHandle[RETRY_KEY] = payload
        back()
    }

    override fun repeatFromHistory(payload: SwapSettingsPayload.RepeatOperation) {
        val controller = requireNotNull(navigationHoldersRegistry.firstAttachedNavController)
        if (controller.popBackStack(R.id.swapHistoryFragment, true)) {
            controller.currentBackStackEntry?.savedStateHandle?.set(RETRY_KEY, payload)
        }
    }

    override fun reviewRemainingSwap(payload: SwapOperationPayload) {
        navigationBuilder().action(R.id.action_review_remaining_swap)
            .setArgs(SwapConfirmationFragment.createPayload(payload))
            .navigateInFirstAttachedContext()
    }

    private companion object {
        const val RETRY_KEY = "swap.retry"
    }

    override fun finishSwap(returnToTab: Boolean) {
        if (returnToTab) {
            back()
        } else {
            navigationBuilder().action(R.id.action_finish_swap_flow)
                .navigateInFirstAttachedContext()
        }
    }

    override fun openMain() {
        commonDelegate.openMain()
    }
}
