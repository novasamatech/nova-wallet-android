package io.novafoundation.nova.feature_swap_api.domain.swap

interface SwapOnChainTracking {

    suspend fun trackActiveSwaps()
}
