package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import android.util.Log
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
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
