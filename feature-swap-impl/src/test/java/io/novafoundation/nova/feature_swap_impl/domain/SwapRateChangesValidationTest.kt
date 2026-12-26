package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.acceptsAmounts
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SwapRateChangesValidationTest {

    @Test
    fun `pay accepts the net minimum payout down to the last plank`() {
        val pay = 200.toBigInteger()
        val grossLimit = SwapLimit.SpecifiedIn(pay, amountOutQuote = 105.toBigInteger(), amountOutMin = 103.toBigInteger())
        val limit = reviewedLimit(grossLimit, reviewedOut = 100, netMinimum = 98)

        assertTrue(limit.acceptsAmounts(pay, 98.toBigInteger()))
        assertFalse(limit.acceptsAmounts(pay, 97.toBigInteger()))
    }

    @Test
    fun `receive requote respects the pay ceiling and rate when the estimated payout changes`() {
        val grossLimit = SwapLimit.SpecifiedOut(amountOut = 110.toBigInteger(), amountInQuote = 190.toBigInteger(), amountInMax = 200.toBigInteger())
        val limit = reviewedLimit(grossLimit, reviewedOut = 100, netMinimum = 100)

        assertTrue(limit.acceptsAmounts(amountIn = 200.toBigInteger(), amountOut = 100.toBigInteger()))
        assertTrue(limit.acceptsAmounts(amountIn = 180.toBigInteger(), amountOut = 90.toBigInteger()))
        assertFalse(limit.acceptsAmounts(amountIn = 181.toBigInteger(), amountOut = 90.toBigInteger()))
        assertFalse(limit.acceptsAmounts(amountIn = 201.toBigInteger(), amountOut = 110.toBigInteger()))
    }

    private fun reviewedLimit(grossLimit: SwapLimit, reviewedOut: Int, netMinimum: Int): SwapLimit {
        val operation = mock(AtomicSwapOperation::class.java)
        val fee = mock(SwapFee::class.java)
        val quote = mock(SwapQuote::class.java)
        val payload = mock(SwapPayload::class.java)
        val segment = SwapFee.SwapSegment(
            fee = mock(AtomicSwapOperationFee::class.java),
            operation = operation,
            netFlow = SwapFee.SwapSegment.SegmentNetFlow(200.toBigInteger(), reviewedOut.toBigInteger(), netMinimum.toBigInteger()),
        )
        `when`(operation.estimatedSwapLimit).thenReturn(grossLimit)
        `when`(fee.segments).thenReturn(listOf(segment))
        `when`(quote.planksOut).thenReturn(reviewedOut.toBigInteger())
        `when`(payload.fee).thenReturn(fee)
        `when`(payload.swapQuote).thenReturn(quote)

        return payload.reviewedSwapLimit()
    }
}
