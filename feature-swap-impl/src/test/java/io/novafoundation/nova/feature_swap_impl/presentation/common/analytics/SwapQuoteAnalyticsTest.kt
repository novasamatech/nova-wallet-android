package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_core_api.data.primitive.errors.SwapQuoteException
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuoteRefreshOrigin
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import io.novafoundation.nova.test_shared.argThat
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

class SwapQuoteAnalyticsTest {

    private val analyticsService = mock(AnalyticsService::class.java)

    @Test
    fun `a form quote failure reports only a closed network reason even when wrapped`() = runTest {
        val error = QuoteProviderException.Unavailable(IOException("private network detail"))
        analyticsService.trackQuoteFailure(QuotingState.Error(error), QuoteRefreshOrigin.USER_INPUT)

        verify(analyticsService).track(argThat { it.name == "swap_quote_failed" && it.properties == mapOf("reason" to "network_error") })
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `an unclassified quote failure reports unknown without exposing the exception`() = runTest {
        analyticsService.trackQuoteFailure(QuotingState.Error(IllegalStateException("private detail")), QuoteRefreshOrigin.USER_INPUT)

        verify(analyticsService).track(argThat { it.name == "swap_quote_failed" && it.properties == mapOf("reason" to "unknown") })
    }

    @Test
    fun `subscription refreshes and non-retryable form states stay silent`() = runTest {
        analyticsService.trackQuoteFailure(QuotingState.Error(IOException()), QuoteRefreshOrigin.SUBSCRIPTION)
        val constraints = DecimalInputConstraints.Bounded(maxFractionDigits = 8, maxIntegerDigits = 15)
        val states = listOf(
            QuotingState.Default,
            QuotingState.Loading,
            QuotingState.Error(SwapQuoteException.NoRoute),
            QuotingState.Error(SwapQuoteException.NotEnoughLiquidity),
            QuotingState.Error(SwapRegionUnavailableException()),
            QuotingState.Error(QuoteProviderException.AmountPrecisionExceeded(constraints))
        )
        states.forEach { analyticsService.trackQuoteFailure(it, QuoteRefreshOrigin.USER_INPUT) }

        verifyNoInteractions(analyticsService)
    }
}
