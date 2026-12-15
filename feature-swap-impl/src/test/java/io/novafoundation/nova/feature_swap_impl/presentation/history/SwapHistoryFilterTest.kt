package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryFilterTest {

    @Test
    fun `active and finished filters retain uncertain swaps among active only`() {
        SwapHistoryRecord.Status.entries.forEach { status ->
            val record = mock(SwapHistoryRecord::class.java)
            val active = status in setOf(SwapHistoryRecord.Status.PENDING, SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN)
            whenever(record.status).thenReturn(status)
            whenever(record.isActive).thenReturn(active)

            assertEquals(true, SwapHistoryStatusFilter.ALL.matches(record))
            assertEquals(active, SwapHistoryStatusFilter.ACTIVE.matches(record))
            assertEquals(!active && status != SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryStatusFilter.FINISHED.matches(record))
        }
    }

    @Test
    fun `route filters distinguish direct external on chain and mixed without duplicating a swap`() {
        val onChain = mock(SwapHistoryStep.OnChain::class.java)
        val external = mock(SwapHistoryStep.ExchangerA::class.java)
        val direct = record(listOf(external))
        val chain = record(listOf(onChain))
        val mixed = record(listOf(onChain, external))

        assertEquals(listOf(chain), listOf(direct, chain, mixed).filter(SwapHistoryRouteFilter.ON_CHAIN::matches))
        assertEquals(listOf(direct, mixed), listOf(direct, chain, mixed).filter(SwapHistoryRouteFilter.EXTERNAL::matches))
        assertEquals(listOf(mixed), listOf(direct, chain, mixed).filter(SwapHistoryRouteFilter.MIXED::matches))
    }

    private fun record(steps: List<SwapHistoryStep>): SwapHistoryRecord {
        val record = mock(SwapHistoryRecord::class.java)
        whenever(record.steps).thenReturn(steps)
        return record
    }
}
