package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State

object OnPageErrorStateProvider : TransactionStateMachine.StateProvider<Action.PageError> {

    override fun getState(
        action: Action.PageError,
        state: State,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
    ): State {
        // The failure of a request the list no longer waits for must not remove the loader of the current one
        if (!state.isWaitingFor(action.failedRequest)) return state

        return stopLoadingAfter(action.error, state, sideEffectListener)
    }
}

object OnFirstPageSyncFailedStateProvider : TransactionStateMachine.StateProvider<Action.FirstPageSyncFailed> {

    override fun getState(
        action: Action.FirstPageSyncFailed,
        state: State,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
    ): State {
        return stopLoadingAfter(action.error, state, sideEffectListener)
    }
}

private fun stopLoadingAfter(
    error: Throwable,
    state: State,
    sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
): State {
    sideEffectListener(TransactionStateMachine.SideEffect.ErrorEvent(error))

    return when (state) {
        is State.EmptyProgress -> State.Empty(
            allAvailableFilters = state.allAvailableFilters,
            usedFilters = state.usedFilters
        )
        is State.NewPageProgress -> State.Data(
            nextPageOffset = state.pendingRequest.offset,
            data = state.data,
            allAvailableFilters = state.allAvailableFilters,
            usedFilters = state.usedFilters
        )
        else -> state
    }
}
