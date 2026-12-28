package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmWatchTiming
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class EvmWatchTimingTest {

    private val chain = mock(Chain::class.java)

    private val config = mock(Chain.Additional::class.java)

    @Test
    fun `missing zero and negative block durations use the Ethereum fallback`() {
        assertEquals(120.seconds, chain.evmWatchTiming.waitBudget)
        `when`(chain.additional).thenReturn(config)
        for (value in listOf(null, 0L, -1L)) {
            `when`(config.defaultBlockTimeMillis).thenReturn(value)
            val timing = chain.evmWatchTiming
            assertEquals(120.seconds, timing.waitBudget)
            assertEquals(36.seconds, timing.droppedWindow)
            assertEquals(4.seconds, timing.pollIntervalForAge(Duration.ZERO))
            assertEquals(36.seconds, timing.pollIntervalForAge(120.seconds))
            assertEquals(120.seconds, timing.pollIntervalForAge(1.hours))
        }
    }

    @Test
    fun `uses configured milliseconds with a one minute floor and ten block wait`() {
        `when`(chain.additional).thenReturn(config)
        `when`(config.defaultBlockTimeMillis).thenReturn(500L, 6_000L, 6_001L)
        val fast = chain.evmWatchTiming
        assertEquals(60.seconds, fast.waitBudget)
        assertEquals(1.seconds, fast.pollIntervalForAge(Duration.ZERO))
        assertEquals(30.seconds, fast.droppedWindow)
        assertEquals(60.seconds, chain.evmWatchTiming.waitBudget)
        assertEquals(60_010.milliseconds, chain.evmWatchTiming.waitBudget)
    }
}
