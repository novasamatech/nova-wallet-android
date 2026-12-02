package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.PageRequest

object OnFiltersChangedStateProvider : TransactionStateMachine.StateProvider<Action.FiltersChanged> {

    override fun getState(
        action: Action.FiltersChanged,
        state: TransactionStateMachine.State,
        sideEffectListener: (TransactionStateMachine.SideEffect) -> Unit
    ): TransactionStateMachine.State {
        val newFilters = action.newUsedFilters

        val firstPageRequest = if (canUseCache(state.allAvailableFilters, newFilters)) {
            sideEffectListener(TransactionStateMachine.SideEffect.TriggerCache)

            null
        } else {
            PageRequest(PageOffset.Loadable.FirstPage, newFilters).also { request ->
                sideEffectListener(TransactionStateMachine.SideEffect.LoadPage(request))
            }
        }

        return TransactionStateMachine.State.EmptyProgress(
            allAvailableFilters = state.allAvailableFilters,
            usedFilters = newFilters,
            pendingRequest = firstPageRequest
        )
    }
}
