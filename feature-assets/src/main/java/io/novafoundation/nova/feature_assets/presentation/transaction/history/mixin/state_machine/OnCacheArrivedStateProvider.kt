package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action

/**
 * The cached first page is the start of the list: when it arrives the list is rebuilt from it, and the pages
 * after it are requested anew. Answers to the requests sent before are outdated from that moment on.
 *
 * Not so under filters the cache cannot serve: for the same account the cached page is ignored, the state stays
 * as it is and the request it waits for stays current.
 */
object OnCacheArrivedStateProvider : TransactionStateMachine.StateProvider<Action.CachePageArrived> {

    override fun getState(
        action: Action.CachePageArrived,
        state: TransactionStateMachine.State,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
    ): TransactionStateMachine.State {
        val nextOffset = action.newPage.nextOffset

        return when {
            !canUseCache(state.allAvailableFilters, state.usedFilters) -> stateCanNotUseCache(action, sideEffectListener, state)

            nextOffset is PageOffset.Loadable -> statePageIsLoadable(action, sideEffectListener, nextOffset, state)

            action.newPage.isEmpty() -> TransactionStateMachine.State.Empty(
                allAvailableFilters = state.allAvailableFilters,
                usedFilters = state.usedFilters
            )

            else -> TransactionStateMachine.State.FullData(
                data = action.newPage,
                allAvailableFilters = state.allAvailableFilters,
                usedFilters = state.usedFilters
            )
        }
    }

    private fun stateCanNotUseCache(
        action: Action.CachePageArrived,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit,
        state: TransactionStateMachine.State
    ) = if (action.accountChanged) {
        // trigger cold load for new account when not able to use cache
        val firstPageRequest = requestPage(PageOffset.Loadable.FirstPage, state.usedFilters, sideEffectListener)

        TransactionStateMachine.State.EmptyProgress(
            allAvailableFilters = state.allAvailableFilters,
            usedFilters = state.usedFilters,
            pendingRequest = firstPageRequest
        )
    } else {
        // if account is the same - ignore new page, since cache is not used
        state
    }

    private fun statePageIsLoadable(
        action: Action.CachePageArrived,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit,
        nextOffset: PageOffset.Loadable,
        state: TransactionStateMachine.State
    ) = if (action.newPage.size < TransactionStateMachine.PAGE_SIZE) {
        // cache page doesn't have enough items but we can load them
        val nextPageRequest = requestPage(nextOffset, state.usedFilters, sideEffectListener)

        if (action.newPage.isEmpty()) {
            TransactionStateMachine.State.EmptyProgress(state.allAvailableFilters, state.usedFilters, nextPageRequest)
        } else {
            TransactionStateMachine.State.NewPageProgress(nextPageRequest, action.newPage, state.allAvailableFilters, state.usedFilters)
        }
    } else {
        // cache page has enough items so we wont load next page automatically
        if (action.newPage.isEmpty()) {
            TransactionStateMachine.State.Empty(state.allAvailableFilters, state.usedFilters)
        } else {
            TransactionStateMachine.State.Data(nextOffset, action.newPage, state.allAvailableFilters, state.usedFilters)
        }
    }
}
