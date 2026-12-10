package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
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

    fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): SwapHistoryItemModel {
        val paySymbol = symbol(record.assetIn, chains)
        val receiveSymbol = symbol(record.assetOut, chains)
        val amount = when (val receive = record.receive) {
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
            is SwapHistoryReceive.Estimated -> formatPay(record.pay, paySymbol)
            SwapHistoryReceive.Unknown -> when (record.status) {
                Status.COMPLETED, Status.REFUNDED -> "—"
                Status.NOT_STARTED, Status.PENDING, Status.FAILED, Status.ON_HOLD, Status.EXPIRED, Status.UNKNOWN -> formatPay(record.pay, paySymbol)
            }
        }

        return SwapHistoryItemModel(
            id = record.id,
            pair = resourceManager.getString(R.string.swap_history_pair, paySymbol.value, receiveSymbol.value),
            amount = amount,
            status = status(record.status),
            date = record.createdAt?.let { resourceManager.formatDateTime(it) },
        )
    }

    fun formatPay(pay: SwapHistoryPay, symbol: TokenSymbol): CharSequence {
        val amount = tokenFormatter.formatToken(pay.amount, symbol)
        return when (pay) {
            is SwapHistoryPay.Paid -> amount
            is SwapHistoryPay.Estimated -> resourceManager.getString(R.string.swap_history_estimated_amount, amount)
        }
    }

    fun status(status: Status): String {
        val label = when (status) {
            Status.NOT_STARTED -> R.string.swap_history_not_started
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

    fun symbol(asset: FullChainAssetId, chains: Map<ChainId, Chain>): TokenSymbol {
        return chains[asset.chainId]?.assetsById?.get(asset.assetId)?.symbol
            ?: TokenSymbol(resourceManager.getString(R.string.swap_history_unknown_token))
    }
}
