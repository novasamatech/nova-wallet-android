package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount

sealed interface SwapRemainingRoute {

    data object Unavailable : SwapRemainingRoute

    class Available(val record: SwapHistoryRecord, val credit: ChainAssetIdWithAmount) : SwapRemainingRoute
}
