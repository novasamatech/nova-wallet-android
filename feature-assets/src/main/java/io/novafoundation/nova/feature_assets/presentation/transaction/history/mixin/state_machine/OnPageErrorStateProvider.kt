package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State

object OnPageErrorStateProvider : TransactionStateMachine.StateProvider<Action.PageError> {

    override fun getState(
        action: Action.PageError,
        state: State,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
    ): State {
        // The failure of a request the list no longer waits for must not remove the loader of the current one.
        // A failed sync of the cached first page belongs to no request and is applied as before.
        val failedRequest = action.failedRequest
        if (failedRequest != null && !state.isWaitingFor(failedRequest)) return state

        sideEffectListener(TransactionStateMachine.SideEffect.ErrorEvent(action.error))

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
}
