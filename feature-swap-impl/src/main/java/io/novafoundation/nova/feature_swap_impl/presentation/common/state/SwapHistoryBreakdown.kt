package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId

internal class SwapHistoryBreakdown(
    val record: SwapHistoryRecord,
    val chains: Map<ChainId, Chain>,
    val prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
) {

    val tokens = prices.mapKeys { it.key.asset.fullId }
}
