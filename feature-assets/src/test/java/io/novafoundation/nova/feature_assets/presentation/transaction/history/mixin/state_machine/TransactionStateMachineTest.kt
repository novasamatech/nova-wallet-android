package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.PageRequest
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.SideEffect
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

/**
 * Uses the history of the device run that showed the defect: 63 rows in the stored first page, 13 on the
 * second page, 76 in all, and a source that answers the cursor after the second page with "no more data".
 */
class TransactionStateMachineTest {

    private val chainAsset = mock(Chain.Asset::class.java)

    private val allFilters = TransactionFilter.values().toSet()

    private val transfersOnly = setOf(TransactionFilter.TRANSFER)

    private var state: State = State.EmptyProgress(allFilters, allFilters, pendingRequest = null)

    private val requests = mutableListOf<PageRequest>()

    private val reportedErrors = mutableListOf<Throwable>()

    private var cacheTriggers = 0

    @Test
    fun `answer that ends the list for an earlier cursor does not cut the list after the cached page arrives again`() {
        val secondPageRequest = cachedPageArrives(rows(1..63))
        val thirdPageRequest = answer(secondPageRequest, secondPage())

        val secondPageRequestAfterReset = cachedPageArrives(rows(1..63))
        answer(thirdPageRequest, noMoreData())

        assertTrue(state is State.NewPageProgress)
        assertEquals(ids(1..63), shownIds())

        val thirdPageRequestAfterReset = answer(secondPageRequestAfterReset, secondPage())
        answer(thirdPageRequestAfterReset, noMoreData())

        assertTrue(state is State.FullData)
        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `empty cached page of a first sync followed by the stored page ends with all rows`() {
        val secondPageRequest = cachedPageArrives(emptyList())
        val thirdPageRequest = answer(secondPageRequest, secondPage())

        val secondPageRequestAfterReset = cachedPageArrives(rows(1..63))
        answer(thirdPageRequest, noMoreData())
        val thirdPageRequestAfterReset = answer(secondPageRequestAfterReset, secondPage())
        answer(thirdPageRequestAfterReset, noMoreData())

        assertTrue(state is State.FullData)
        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `two answers for one cursor do not duplicate rows`() {
        val earlierRequest = cachedPageArrives(rows(1..63))
        val currentRequest = cachedPageArrives(rows(1..63))

        answer(earlierRequest, secondPage())
        assertEquals(ids(1..63), shownIds())

        val thirdPageRequest = answer(currentRequest, secondPage())
        answer(thirdPageRequest, noMoreData())

        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `answer delivered a second time for the same request changes nothing`() {
        val secondPageRequest = cachedPageArrives(rows(1..63))
        answer(secondPageRequest, secondPage())
        val stateAfterTheAnswer = state

        perform(Action.NewPage(secondPage(), secondPageRequest))

        assertSame(stateAfterTheAnswer, state)
        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `failure of an earlier request does not remove the loader of the current one`() {
        val earlierRequest = cachedPageArrives(rows(1..63))
        val currentRequest = cachedPageArrives(rows(1..63))
        val stateWaitingForCurrentRequest = state

        perform(Action.PageError(IllegalStateException("earlier request"), failedRequest = earlierRequest))

        assertSame(stateWaitingForCurrentRequest, state)
        assertEquals(emptyList<Throwable>(), reportedErrors)

        val thirdPageRequest = answer(currentRequest, secondPage())
        answer(thirdPageRequest, noMoreData())
        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `failure of the current request stops the loader and leaves the next page loadable, as before`() {
        val currentRequest = cachedPageArrives(rows(1..63))
        val failure = IllegalStateException("current request")

        perform(Action.PageError(failure, failedRequest = currentRequest))

        val stoppedState = state as State.Data
        assertEquals(ids(1..63), shownIds())
        assertEquals(CURSOR_AFTER_FIRST_PAGE, stoppedState.nextPageOffset)
        assertEquals(listOf<Throwable>(failure), reportedErrors)
    }

    @Test
    fun `failed sync of the cached first page is applied whatever the list waits for, as before`() {
        val firstSyncFailure = IllegalStateException("first sync")
        perform(Action.FirstPageSyncFailed(firstSyncFailure))
        assertTrue(state is State.Empty)

        cachedPageArrives(rows(1..63))
        val refreshFailure = IllegalStateException("refresh")
        perform(Action.FirstPageSyncFailed(refreshFailure))

        assertTrue(state is State.Data)
        assertEquals(ids(1..63), shownIds())
        assertEquals(listOf<Throwable>(firstSyncFailure, refreshFailure), reportedErrors)
    }

    @Test
    fun `answer of a request the list stopped waiting for is not appended when a scroll requests the page again`() {
        val abandonedRequest = cachedPageArrives(rows(1..63))
        perform(Action.FirstPageSyncFailed(IllegalStateException("refresh")))

        perform(Action.Scrolled(currentItemIndex = 62))
        val requestAfterScroll = requests.last()
        answer(abandonedRequest, secondPage())

        assertEquals(ids(1..63), shownIds())

        val thirdPageRequest = answer(requestAfterScroll, secondPage())
        answer(thirdPageRequest, noMoreData())
        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `full cached page waits for a scroll before the next page is requested, as before`() {
        perform(Action.CachePageArrived(cachedPage(rows(1..100)), accountChanged = true))

        assertTrue(state is State.Data)
        assertEquals(emptyList<PageRequest>(), requests)

        perform(Action.Scrolled(currentItemIndex = 10))
        assertEquals(emptyList<PageRequest>(), requests)

        perform(Action.Scrolled(currentItemIndex = 50))
        val secondPageRequest = requests.single()
        assertEquals(CURSOR_AFTER_FIRST_PAGE, secondPageRequest.offset)

        answer(secondPageRequest, DataPage(PageOffset.FullData, rows(101..113)))
        assertTrue(state is State.FullData)
        assertEquals(ids(1..113), shownIds())
    }

    @Test
    fun `changing to filters the cache cannot serve requests the first page and drops the answers of earlier requests`() {
        val requestOfAllFilters = cachedPageArrives(rows(1..63))

        perform(Action.FiltersChanged(transfersOnly))

        val requestOfTransfers = requests.last()
        assertEquals(PageOffset.Loadable.FirstPage, requestOfTransfers.offset)
        assertEquals(transfersOnly, requestOfTransfers.filters)
        assertTrue(state is State.EmptyProgress)

        answer(requestOfAllFilters, secondPage())
        assertTrue(state is State.EmptyProgress)

        answer(requestOfTransfers, DataPage(PageOffset.FullData, rows(1..5)))
        assertTrue(state is State.FullData)
        assertEquals(ids(1..5), shownIds())
        assertEquals(transfersOnly, state.usedFilters)
    }

    @Test
    fun `changing back to all filters asks for the cached page and requests nothing, as before`() {
        perform(Action.FiltersChanged(transfersOnly))
        val requestOfTransfers = requests.single()

        perform(Action.FiltersChanged(allFilters))

        assertEquals(1, cacheTriggers)
        assertEquals(listOf(requestOfTransfers), requests)
        assertNull((state as State.EmptyProgress).pendingRequest)

        answer(requestOfTransfers, DataPage(PageOffset.FullData, rows(1..5)))
        assertTrue(state is State.EmptyProgress)
    }

    @Test
    fun `cached page is ignored under filters it cannot serve unless the account changed, as before`() {
        perform(Action.FiltersChanged(transfersOnly))
        val stateOfTransfers = state

        perform(Action.CachePageArrived(cachedPage(rows(1..63)), accountChanged = false))

        assertSame(stateOfTransfers, state)
        assertEquals(1, requests.size)
    }

    @Test
    fun `account change under filters the cache cannot serve requests the first page of the new account`() {
        perform(Action.FiltersChanged(transfersOnly))
        val requestOfPreviousAccount = requests.single()

        perform(Action.CachePageArrived(cachedPage(rows(1..63)), accountChanged = true))

        val requestOfNewAccount = requests.last()
        assertEquals(PageOffset.Loadable.FirstPage, requestOfNewAccount.offset)
        assertEquals(transfersOnly, requestOfNewAccount.filters)
        assertTrue(state is State.EmptyProgress)

        // Same offset and filters as the request of the new account, but sent for the previous one
        answer(requestOfPreviousAccount, DataPage(PageOffset.FullData, rows(1..5)))
        assertTrue(state is State.EmptyProgress)

        answer(requestOfNewAccount, DataPage(PageOffset.FullData, rows(6..9)))
        assertEquals(ids(6..9), shownIds())
    }

    @Test
    fun `request the state waits for is the very request that was sent`() {
        cachedPageArrives(rows(1..63))
        assertSame(requests.last(), (state as State.NewPageProgress).pendingRequest)

        perform(Action.FiltersChanged(transfersOnly))
        assertSame(requests.last(), (state as State.EmptyProgress).pendingRequest)

        perform(Action.CachePageArrived(cachedPage(rows(1..63)), accountChanged = true))
        assertSame(requests.last(), (state as State.EmptyProgress).pendingRequest)

        answer(requests.last(), DataPage(CURSOR_AFTER_FIRST_PAGE, rows(1..100)))
        perform(Action.Scrolled(currentItemIndex = 99))
        assertSame(requests.last(), (state as State.NewPageProgress).pendingRequest)
    }

    @Test
    fun `account change with all filters shows the cached page of the new account`() {
        val requestOfPreviousAccount = cachedPageArrives(rows(1..63))

        val requestOfNewAccount = cachedPageArrives(rows(200..210), accountChanged = true)
        answer(requestOfPreviousAccount, secondPage())

        assertEquals(ids(200..210), shownIds())

        answer(requestOfNewAccount, noMoreData())
        assertTrue(state is State.FullData)
        assertEquals(ids(200..210), shownIds())
    }

    /**
     * @return the request for the page after the cached one, which a cached page shorter than a full page triggers
     */
    private fun cachedPageArrives(rows: List<Operation>, accountChanged: Boolean = false): PageRequest {
        return lastRequestAfter(Action.CachePageArrived(cachedPage(rows), accountChanged))
    }

    /**
     * @return the last request sent so far: the one this answer triggered, when the answer was applied
     */
    private fun answer(request: PageRequest, page: DataPage<Operation>): PageRequest {
        return lastRequestAfter(Action.NewPage(page, request))
    }

    private fun lastRequestAfter(action: Action): PageRequest {
        perform(action)

        return requests.last()
    }

    private fun perform(action: Action) {
        state = TransactionStateMachine.transition(
            action,
            state
        ) { sideEffect ->
            when (sideEffect) {
                is SideEffect.LoadPage -> requests += sideEffect.request
                is SideEffect.ErrorEvent -> reportedErrors += sideEffect.error
                SideEffect.TriggerCache -> cacheTriggers++
            }
        }
    }

    private fun shownIds(): List<String> = (state as State.WithData).data.map { it.id }

    private fun ids(numbers: IntRange): List<String> = rows(numbers).map { it.id }

    private fun cachedPage(rows: List<Operation>) = DataPage(CURSOR_AFTER_FIRST_PAGE, rows)

    private fun secondPage() = DataPage(CURSOR_AFTER_SECOND_PAGE, rows(64..76))

    private fun noMoreData() = DataPage<Operation>(PageOffset.FullData, emptyList())

    private fun rows(numbers: IntRange): List<Operation> = numbers.map { number ->
        Operation(
            id = "operation-$number",
            address = "address",
            type = Operation.Type.Transfer(
                myAddress = "address",
                amount = BigInteger.ONE,
                fiatAmount = null,
                receiver = "address",
                sender = "sender",
                fee = null
            ),
            time = number.toLong(),
            chainAsset = chainAsset,
            extrinsicHash = null,
            status = Operation.Status.COMPLETED
        )
    }

    private companion object {

        val CURSOR_AFTER_FIRST_PAGE = PageOffset.Loadable.Cursor("after the first page")
        val CURSOR_AFTER_SECOND_PAGE = PageOffset.Loadable.Cursor("after the second page")
    }
}
