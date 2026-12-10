package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Entries that navigation delivers to a form that is already alive: Retry after a failed swap, and the return to
 * the tab form after a completed one. Each starts a new visit in [SwapFormVisitTracker] before the form reacts to
 * it; without that the visit stays the earlier one and `swap_screen_opened` is not sent for the entry.
 */
class SwapFormRouterEntries(
    private val swapRouter: SwapRouter,
    private val selectedAccountUseCase: SelectedAccountUseCase,
    private val visitTracker: SwapFormVisitTracker,
    private val display: SwapFormDisplay
) {

    /**
     * Starts handling the entries for the lifetime of [scope]: each accepted entry starts a visit, which sends its
     * analytics, and an accepted retry is then passed to [applyRetry] to refill the form.
     */
    fun launchIn(scope: CoroutineScope, applyRetry: (SwapSettingsPayload.RepeatOperation) -> Unit) {
        launchRetries(scope, applyRetry)
        launchCompletions(scope)
    }

    /** A retry of another wallet's swap is dropped: it starts no visit and does not reach the form. */
    private fun launchRetries(scope: CoroutineScope, applyRetry: (SwapSettingsPayload.RepeatOperation) -> Unit) {
        swapRouter.observeSwapRetries()
            .filter { retry -> retry.belongsToSelectedWallet() }
            .onEach { retry ->
                visitTracker.onEntry(retry.source)
                applyRetry(retry)
            }
            .launchIn(scope)
    }

    /**
     * Only the tab form takes completions: the completion mark is left on the main screen entry, which a standalone
     * form opened over the main screen also reaches.
     */
    private fun launchCompletions(scope: CoroutineScope) {
        if (display != SwapFormDisplay.TAB) return

        swapRouter.observeSwapCompletions()
            .onEach { visitTracker.onSwapCompleted() }
            .launchIn(scope)
    }

    private suspend fun SwapSettingsPayload.RepeatOperation.belongsToSelectedWallet(): Boolean {
        val selectedMetaAccountId = selectedAccountUseCase.getSelectedMetaAccount().id

        return metaAccountId == null || metaAccountId == selectedMetaAccountId
    }
}
