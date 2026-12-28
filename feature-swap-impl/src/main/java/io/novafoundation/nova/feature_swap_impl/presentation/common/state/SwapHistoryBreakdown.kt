package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId

internal class SwapHistoryBreakdown(
    val record: SwapHistoryRecord,
    val firstStep: Int = 0,
    val chains: Map<ChainId, Chain>,
    val lastStep: Int = record.steps.lastIndex,
    val prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
) {

    val feeRecord = record.copy(steps = record.steps.slice(firstStep..lastStep))

    val tokens = prices.mapKeys { it.key.asset.fullId }
}
