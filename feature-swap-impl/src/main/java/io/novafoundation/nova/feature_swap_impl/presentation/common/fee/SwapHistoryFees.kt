package io.novafoundation.nova.feature_swap_impl.presentation.common.fee

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.interactor.totalFeeInFiat
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId

internal val SwapHistoryRecord.hasNetworkFees: Boolean
    get() = steps.any { it.networkFees.isNotEmpty() }

internal fun SwapHistoryRecord.networkFeeRequests(chains: Map<ChainId, Chain>): List<SwapHistoryPriceSource.Request> {
    val timestamp = createdAt ?: return emptyList()
    return steps.flatMap { it.networkFees }
        .map { it.amount.chainAssetId }
        .distinct()
        .mapNotNull { id ->
            val asset = chains[id.chainId]?.assetsById?.get(id.assetId) ?: return@mapNotNull null
            SwapHistoryPriceSource.Request(asset = asset, timestampMillis = timestamp)
        }
}

internal fun SwapHistoryRecord.networkFeeTotal(prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>): FiatAmount? {
    val timestamp = createdAt ?: return null
    if (steps.any { it.networkFees.isEmpty() }) return null

    val tokens = prices.filterKeys { it.timestampMillis == timestamp }.mapKeys { it.key.asset.fullId }
    return steps.flatMap { it.networkFees }.map { it.amount }.totalFeeInFiat(tokens)
}

internal fun FiatFormatter.formatHistoryFeeTotal(
    record: SwapHistoryRecord,
    prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    resourceManager: ResourceManager,
): CharSequence {
    val total = record.networkFeeTotal(prices)
    if (total == null) return "—"

    val amount = formatFiat(fiatAmount = total.price, currency = total.currency)
    val isEstimated = record.steps.any { step -> step.networkFees.any { it.isEstimated } }
    return if (isEstimated) resourceManager.getString(R.string.swap_history_estimated_amount, amount) else amount
}
