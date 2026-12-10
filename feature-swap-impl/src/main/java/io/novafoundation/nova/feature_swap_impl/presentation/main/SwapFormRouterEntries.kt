package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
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

    /** Retries to apply to the form. A retry of another wallet's swap is dropped and starts no visit. */
    fun observeRetries(): Flow<SwapSettingsPayload.RepeatOperation> {
        return swapRouter.observeSwapRetries()
            .filter { retry -> retry.belongsToSelectedWallet() }
            .onEach { retry -> visitTracker.onEntry(retry.source) }
    }

    /**
     * Completions that start a new visit from the tab. Only the tab form takes them: the completion mark is left
     * on the main screen entry, which a standalone form opened over the main screen also reaches.
     */
    fun observeCompletions(): Flow<Unit> {
        if (display != SwapFormDisplay.TAB) return emptyFlow()

        return swapRouter.observeSwapCompletions()
            .onEach { visitTracker.onSwapCompleted() }
    }

    private suspend fun SwapSettingsPayload.RepeatOperation.belongsToSelectedWallet(): Boolean {
        val selectedMetaAccountId = selectedAccountUseCase.getSelectedMetaAccount().id

        return metaAccountId == null || metaAccountId == selectedMetaAccountId
    }
}
