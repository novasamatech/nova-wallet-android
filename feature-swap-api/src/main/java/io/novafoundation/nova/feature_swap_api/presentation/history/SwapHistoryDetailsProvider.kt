package io.novafoundation.nova.feature_swap_api.presentation.history

import kotlinx.coroutines.flow.Flow

interface SwapHistoryDetailsProvider {

    /** Collect while visible to follow this wallet's saved operation. Null means it no longer exists. */
    fun observeDetails(metaAccountId: Long, operationId: String): Flow<SwapHistoryDetailsModel?>
}
