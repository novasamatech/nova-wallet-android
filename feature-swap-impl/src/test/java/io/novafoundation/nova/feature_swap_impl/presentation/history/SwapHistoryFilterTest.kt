package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Route
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Status
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryFilterTest {

    @Test
    fun `each saved status belongs to exactly one group and defaults include every group`() {
        SwapHistoryRecord.Status.entries.forEach { status ->
            val record = record(status = status)
            val expected = when (status) {
                SwapHistoryRecord.Status.COMPLETED -> Status.COMPLETED
                SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.REFUNDED, SwapHistoryRecord.Status.EXPIRED -> Status.FAILED_AND_REFUNDED
                SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PENDING, SwapHistoryRecord.Status.PARTIALLY_COMPLETED,
                SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> Status.PENDING
            }
            val matches = Status.entries.filter { SwapHistoryFilters(statuses = setOf(it)).matches(record) }

            assertEquals(listOf(expected), matches)
            assertTrue(SwapHistoryFilters().matches(record))
        }
    }

    @Test
    fun `a swap requiring continuation remains in pending`() {
        val record = record(status = SwapHistoryRecord.Status.FAILED)
        val continuation = SwapContinuation.Available(
            firstStep = 1,
            funding = SwapContinuation.Funding.Direct,
            order = SwapContinuation.Order.New,
        )
        whenever(record.continuation).thenReturn(continuation)

        assertTrue(SwapHistoryFilters(statuses = setOf(Status.PENDING)).matches(record))
        assertFalse(SwapHistoryFilters(statuses = setOf(Status.FAILED_AND_REFUNDED)).matches(record))
    }

    @Test
    fun `mixed swaps belong to ChangeNOW and groups combine with AND`() {
        val onChain = mock(SwapHistoryStep.OnChain::class.java)
        val external = mock(SwapHistoryStep.ExchangerA::class.java)
        val direct = record(steps = listOf(external))
        val chain = record(steps = listOf(onChain))
        val mixed = record(steps = listOf(onChain, external))
        val records = listOf(direct, chain, mixed)

        assertEquals(listOf(chain), records.filter(SwapHistoryFilters(routes = setOf(Route.ON_CHAIN))::matches))
        assertEquals(listOf(direct, mixed), records.filter(SwapHistoryFilters(routes = setOf(Route.CHANGE_NOW))::matches))
        val completedOnChain = SwapHistoryFilters(statuses = setOf(Status.COMPLETED), routes = setOf(Route.ON_CHAIN))
        assertTrue(records.none(completedOnChain::matches))
        whenever(chain.status).thenReturn(SwapHistoryRecord.Status.COMPLETED)
        assertEquals(listOf(chain), records.filter(completedOnChain::matches))
    }

    @Test
    fun `the final choice in each group remains selected and enabling a choice works`() {
        val filters = SwapHistoryFilters(statuses = setOf(Status.PENDING), routes = setOf(Route.ON_CHAIN))

        assertSame(filters, filters.withStatus(Status.PENDING, checked = false))
        assertSame(filters, filters.withRoute(Route.ON_CHAIN, checked = false))
        assertEquals(setOf(Status.PENDING, Status.COMPLETED), filters.withStatus(Status.COMPLETED, checked = true).statuses)
        assertEquals(Route.entries.toSet(), filters.withRoute(Route.CHANGE_NOW, checked = true).routes)
        assertTrue(filters.isFiltered)
        assertFalse(SwapHistoryFilters().isFiltered)
    }

    private fun record(
        status: SwapHistoryRecord.Status = SwapHistoryRecord.Status.PENDING,
        steps: List<SwapHistoryStep> = listOf(mock(SwapHistoryStep.OnChain::class.java)),
    ): SwapHistoryRecord {
        val record = mock(SwapHistoryRecord::class.java)
        whenever(record.status).thenReturn(status)
        whenever(record.steps).thenReturn(steps)
        whenever(record.continuation).thenReturn(SwapContinuation.Unavailable)
        return record
    }
}
