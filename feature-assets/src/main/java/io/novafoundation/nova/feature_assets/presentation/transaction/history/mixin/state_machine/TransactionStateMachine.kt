package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation

object TransactionStateMachine {

    const val PAGE_SIZE = 100

    interface StateProvider<A : Action> {
        fun getState(action: A, state: State, sideEffectListener: (SideEffect) -> Unit): State

        fun canUseCache(
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>
        ) = TransactionStateMachine.canUseCache(allAvailableFilters, usedFilters)

        /**
         * Sends the request for a page and hands it back for the new state to wait for. Every request goes
         * through here, so the request that was sent and the request the state waits for are one object.
         */
        fun requestPage(
            offset: PageOffset.Loadable,
            filters: Set<TransactionFilter>,
            sideEffectListener: (SideEffect) -> Unit
        ): PageRequest {
            val request = PageRequest(offset, filters)
            sideEffectListener(SideEffect.LoadPage(request))

            return request
        }
    }

    /**
     * One request for a page of the list. Requests are told apart by identity, not by content: after the list
     * is reset the same offset is requested anew, and an answer to the earlier request must not be taken for
     * the answer to the new one.
     */
    class PageRequest(
        val offset: PageOffset.Loadable,
        val filters: Set<TransactionFilter>
    )

    sealed class State(
        val allAvailableFilters: Set<TransactionFilter>,
        val usedFilters: Set<TransactionFilter>
    ) {

        interface WithData {
            val data: List<Operation>
        }

        class Empty(
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>
        ) : State(allAvailableFilters, usedFilters)

        /**
         * @param pendingRequest the request the list waits for, or null while it waits for the cached first page
         */
        class EmptyProgress(
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>,
            val pendingRequest: PageRequest?,
        ) : State(allAvailableFilters, usedFilters)

        class Data(
            val nextPageOffset: PageOffset.Loadable,
            override val data: List<Operation>,
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>,
        ) : State(allAvailableFilters, usedFilters), WithData

        class NewPageProgress(
            val pendingRequest: PageRequest,
            override val data: List<Operation>,
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>,
        ) : State(allAvailableFilters, usedFilters), WithData

        class FullData(
            override val data: List<Operation>,
            allAvailableFilters: Set<TransactionFilter>,
            usedFilters: Set<TransactionFilter>,
        ) : State(allAvailableFilters, usedFilters), WithData
    }

    sealed class Action {

        class Scrolled(val currentItemIndex: Int) : Action()

        data class CachePageArrived(
            val newPage: DataPage<Operation>,
            val accountChanged: Boolean
        ) : Action()

        /**
         * @param request the request this page answers. The page is applied only while the list waits for it.
         */
        data class NewPage(val newPage: DataPage<Operation>, val request: PageRequest) : Action()

        /**
         * @param failedRequest the request that failed. The failure is applied only while the list waits for it.
         */
        data class PageError(val error: Throwable, val failedRequest: PageRequest) : Action()

        /**
         * The sync of the cached first page failed. It belongs to no page request, so it is applied
         * whatever the list waits for.
         */
        data class FirstPageSyncFailed(val error: Throwable) : Action()

        class FiltersChanged(val newUsedFilters: Set<TransactionFilter>) : Action()
    }

    sealed class SideEffect {

        data class LoadPage(
            val request: PageRequest,
            val pageSize: Int = PAGE_SIZE,
        ) : SideEffect()

        data class ErrorEvent(val error: Throwable) : SideEffect()

        object TriggerCache : SideEffect()
    }

    fun transition(
        action: Action,
        state: State,
        sideEffectListener: (SideEffect) -> Unit,
    ): State = when (action) {
        is Action.CachePageArrived -> OnCacheArrivedStateProvider.getState(action, state, sideEffectListener)

        is Action.Scrolled -> OnScrolledStateProvider.getState(action, state, sideEffectListener)

        is Action.NewPage -> OnNewPageStateProvider.getState(action, state, sideEffectListener)

        is Action.PageError -> OnPageErrorStateProvider.getState(action, state, sideEffectListener)

        is Action.FirstPageSyncFailed -> OnFirstPageSyncFailedStateProvider.getState(action, state, sideEffectListener)

        is Action.FiltersChanged -> OnFiltersChangedStateProvider.getState(action, state, sideEffectListener)
    }

    private fun canUseCache(
        allAvailableFilters: Set<TransactionFilter>,
        usedFilters: Set<TransactionFilter>
    ) = allAvailableFilters == usedFilters
}

/**
 * Whether the list is waiting for the answer to exactly this request. Answers and failures of any other request
 * are outdated: the list was reset or moved on since they were sent.
 */
fun State.isWaitingFor(request: TransactionStateMachine.PageRequest): Boolean = when (this) {
    is State.EmptyProgress -> pendingRequest === request
    is State.NewPageProgress -> pendingRequest === request
    is State.Empty, is State.Data, is State.FullData -> false
}
