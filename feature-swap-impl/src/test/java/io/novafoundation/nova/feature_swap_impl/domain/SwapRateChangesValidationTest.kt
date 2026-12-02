package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.acceptsReceiveQuote
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapRateChangesValidationTest {

    @Test
    fun `receive requote respects the pay ceiling and rate when the estimated payout changes`() {
        val reviewedOut = 100.toBigInteger()
        val limit = SwapLimit.SpecifiedOut(reviewedOut, amountInQuote = 190.toBigInteger(), amountInMax = 200.toBigInteger())

        assertTrue(limit.acceptsReceiveQuote(reviewedOut, newIn = 200.toBigInteger(), newOut = reviewedOut))
        assertTrue(limit.acceptsReceiveQuote(reviewedOut, newIn = 180.toBigInteger(), newOut = 90.toBigInteger()))
        assertFalse(limit.acceptsReceiveQuote(reviewedOut, newIn = 181.toBigInteger(), newOut = 90.toBigInteger()))
        assertFalse(limit.acceptsReceiveQuote(reviewedOut, newIn = 201.toBigInteger(), newOut = 110.toBigInteger()))
    }
}
