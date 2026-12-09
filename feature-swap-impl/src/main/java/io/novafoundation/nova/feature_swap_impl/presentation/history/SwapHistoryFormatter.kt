package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import javax.inject.Inject

class SwapHistoryFormatter @Inject constructor(
    private val tokenFormatter: TokenFormatter,
    private val resourceManager: ResourceManager,
) {

    fun format(entry: SwapHistoryEntry, chains: Map<ChainId, Chain>): SwapHistoryItemModel {
        val paySymbol = symbol(entry.assetIn, chains)
        val receiveSymbol = symbol(entry.assetOut, chains)
        val amount = when (val receive = entry.receive) {
            is SwapHistoryReceive.Received -> tokenFormatter.formatToken(
                receive.amount,
                receiveSymbol,
                TokenConfig(tokenAmountSign = AmountSign.POSITIVE),
            )
            is SwapHistoryReceive.Refunded -> tokenFormatter.formatToken(
                receive.amount,
                paySymbol,
                TokenConfig(tokenAmountSign = AmountSign.POSITIVE),
            )
            is SwapHistoryReceive.Estimated -> tokenFormatter.formatToken(entry.amountIn, paySymbol)
            SwapHistoryReceive.Unknown -> when (entry.status) {
                Status.COMPLETED, Status.REFUNDED -> "—"
                Status.PENDING, Status.FAILED, Status.ON_HOLD, Status.EXPIRED, Status.UNKNOWN -> tokenFormatter.formatToken(entry.amountIn, paySymbol)
            }
        }

        return SwapHistoryItemModel(
            id = entry.id,
            pair = resourceManager.getString(R.string.swap_history_pair, paySymbol.value, receiveSymbol.value),
            amount = amount,
            status = status(entry.status),
            date = entry.createdAt?.let { resourceManager.formatDateTime(it) },
        )
    }

    fun status(status: Status): String {
        val label = when (status) {
            Status.PENDING -> R.string.transaction_status_pending
            Status.COMPLETED -> R.string.common_completed
            Status.REFUNDED -> R.string.swap_external_refunded
            Status.FAILED -> R.string.common_failed
            Status.ON_HOLD -> R.string.swap_history_on_hold
            Status.EXPIRED -> R.string.common_expired
            Status.UNKNOWN -> R.string.common_unknown
        }
        return resourceManager.getString(label)
    }

    private fun symbol(asset: FullChainAssetId, chains: Map<ChainId, Chain>): TokenSymbol {
        return chains[asset.chainId]?.assetsById?.get(asset.assetId)?.symbol
            ?: TokenSymbol(resourceManager.getString(R.string.swap_history_unknown_token))
    }
}
