package io.novafoundation.nova.feature_swap_api.domain.swap

import kotlinx.coroutines.flow.Flow

interface SwapContinuationIndicator {

    fun hasResumableSwap(): Flow<Boolean>
}
