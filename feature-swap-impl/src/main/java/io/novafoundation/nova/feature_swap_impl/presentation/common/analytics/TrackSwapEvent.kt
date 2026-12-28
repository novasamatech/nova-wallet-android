package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import android.util.Log
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.SwapLoadFailureReason
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuoteRefreshOrigin
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import kotlinx.coroutines.CancellationException

// Resolve the event before navigation clears its owner. Missing analytics must not change a transaction result.
internal suspend fun AnalyticsService.trackSwapEvent(event: suspend () -> AnalyticsEvent) {
    try {
        track(event())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w("Swaps", "Could not track swap event", error)
    }
}

internal suspend fun AnalyticsService.trackQuoteFailure(state: QuotingState, origin: QuoteRefreshOrigin) {
    if (origin != QuoteRefreshOrigin.USER_INPUT || state !is QuotingState.Error || !state.retryable) return

    trackSwapEvent { AnalyticsEvent.SwapQuoteFailed(SwapLoadFailureReason.from(state.error)) }
}
