package io.novafoundation.nova.feature_swap_api.domain.swap

interface SwapExecutionTracking {

    /** Refreshes saved external swaps for one foreground session. Cancellation stops all requests. */
    suspend fun trackWhileForeground()
}
