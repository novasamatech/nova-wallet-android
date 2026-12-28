package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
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
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.toFiatOrNull
import io.novafoundation.nova.common.utils.isPositive
import java.math.BigDecimal
import java.util.Calendar
import javax.inject.Inject

class SwapHistoryFormatter @Inject constructor(
    private val tokenFormatter: TokenFormatter,
    private val fiatFormatter: FiatFormatter,
    private val resourceManager: ResourceManager,
) {

    fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>, now: Long): SwapHistoryItemModel {
        val paySymbol = symbol(record.assetIn, chains)
        val receiveSymbol = symbol(record.assetOut, chains)
        val simulated = record.simulation != ChangeNowSimulation.DISABLED
        val title = resourceManager.getString(R.string.operations_swap_title)
        val amount = record.displayAmount()
        val operationStatus = record.status
        val indicator = when (operationStatus) {
            Status.FAILED, Status.EXPIRED -> SwapHistoryItemModel.Indicator.FAILED
            Status.COMPLETED, Status.REFUNDED -> null
            Status.NOT_STARTED, Status.PENDING, Status.PARTIALLY_COMPLETED, Status.ON_HOLD, Status.UNKNOWN -> SwapHistoryItemModel.Indicator.PENDING
        }

        return SwapHistoryItemModel(
            id = record.id,
            title = if (simulated) resourceManager.getString(R.string.swap_simulation_status, title) else title,
            pair = resourceManager.getString(R.string.swap_history_pair, paySymbol.value, receiveSymbol.value),
            amount = formatAmount(amount, chains),
            amountColor = when {
                amount == null || operationStatus == Status.FAILED || operationStatus == Status.EXPIRED -> R.color.text_secondary
                amount is DisplayAmount.Credit && amount.value.isPositive -> R.color.text_positive
                else -> R.color.text_primary
            },
            indicator = indicator,
            status = status(record, now),
            date = record.createdAt?.let { resourceManager.formatTime(it) },
            createdAt = record.createdAt,
        )
    }

    fun priceRequest(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): SwapHistoryPriceSource.Request? {
        val timestamp = record.createdAt ?: return null
        val amount = record.displayAmount() ?: return null
        val asset = chains[amount.asset.chainId]?.assetsById?.get(amount.asset.assetId) ?: return null
        return SwapHistoryPriceSource.Request(asset = asset, timestampMillis = timestamp)
    }

    fun withFiat(item: SwapHistoryItemModel, record: SwapHistoryRecord, token: HistoricalToken): SwapHistoryItemModel {
        val time = item.date ?: return item
        val amount = record.displayAmount() ?: return item
        val value = token.toFiatOrNull(amount.value) ?: return item
        val fiat = fiatFormatter.formatFiat(value, token.currency)
        return item.copy(date = resourceManager.getString(R.string.transaction_history_fiat_with_time, fiat, time))
    }

    fun formatAmount(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): CharSequence = formatAmount(record.displayAmount(), chains)

    private fun formatAmount(amount: DisplayAmount?, chains: Map<ChainId, Chain>): CharSequence {
        if (amount == null) return "—"

        val symbol = symbol(amount.asset, chains)
        return when (amount) {
            is DisplayAmount.Credit -> {
                val sign = if (amount.value.isPositive) AmountSign.POSITIVE else AmountSign.NONE
                tokenFormatter.formatToken(amount.value, symbol, TokenConfig(tokenAmountSign = sign))
            }
            is DisplayAmount.Debit -> formatPay(amount.pay, symbol)
        }
    }

    private fun SwapHistoryRecord.displayAmount(): DisplayAmount? = when (status) {
        Status.COMPLETED -> (receive as? SwapHistoryReceive.Received)?.amount?.let {
            DisplayAmount.Credit(asset = assetOut, value = it)
        }
        Status.REFUNDED -> (receive as? SwapHistoryReceive.Refunded)?.amount?.let {
            DisplayAmount.Credit(asset = steps.lastOrNull()?.assetIn?.id ?: assetIn, value = it)
        }
        Status.NOT_STARTED, Status.PENDING, Status.PARTIALLY_COMPLETED, Status.ON_HOLD, Status.UNKNOWN, Status.FAILED, Status.EXPIRED ->
            DisplayAmount.Debit(asset = assetIn, pay = pay)
    }

    private sealed class DisplayAmount(val asset: FullChainAssetId, val value: BigDecimal) {

        class Credit(asset: FullChainAssetId, value: BigDecimal) : DisplayAmount(asset = asset, value = value)

        class Debit(asset: FullChainAssetId, val pay: SwapHistoryPay.Known) : DisplayAmount(asset = asset, value = pay.amount)
    }

    fun group(items: List<SwapHistoryItemModel>): Map<SwapHistoryDay, List<SwapHistoryItemModel>> {
        return items.sortedByDescending { it.createdAt }
            .groupBy { item ->
                val timestamp = item.createdAt
                if (timestamp == null) {
                    SwapHistoryDay(startOfDay = null, label = resourceManager.getString(R.string.swap_history_unknown_date))
                } else {
                    val day = Calendar.getInstance().apply {
                        timeInMillis = timestamp
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    SwapHistoryDay(startOfDay = day, label = resourceManager.formatDate(day))
                }
            }
    }

    fun formatPay(pay: SwapHistoryPay.Known, symbol: TokenSymbol): CharSequence {
        val amount = tokenFormatter.formatToken(pay.amount, symbol)
        return when (pay) {
            is SwapHistoryPay.Paid -> amount
            is SwapHistoryPay.Estimated -> resourceManager.getString(R.string.swap_history_estimated_amount, amount)
        }
    }

    fun status(record: SwapHistoryRecord, now: Long): String {
        val simulated = record.simulation != ChangeNowSimulation.DISABLED
        val label = when (record.status) {
            Status.NOT_STARTED -> R.string.swap_history_not_started
            Status.PENDING -> {
                val unknownResult = record.hasUnknownDelayedResult(now)
                if (unknownResult) R.string.swap_history_result_unknown else R.string.transaction_status_pending
            }
            Status.PARTIALLY_COMPLETED -> R.string.swap_history_partially_completed
            Status.COMPLETED -> R.string.common_completed
            Status.REFUNDED -> R.string.swap_external_refunded
            Status.FAILED -> R.string.common_failed
            Status.ON_HOLD -> R.string.swap_history_on_hold
            Status.EXPIRED -> R.string.common_expired
            Status.UNKNOWN -> R.string.common_unknown
        }
        val statusLabel = resourceManager.getString(label)
        return if (simulated) resourceManager.getString(R.string.swap_simulation_status, statusLabel) else statusLabel
    }

    fun symbol(asset: FullChainAssetId, chains: Map<ChainId, Chain>): TokenSymbol {
        return chains[asset.chainId]?.assetsById?.get(asset.assetId)?.symbol
            ?: TokenSymbol(resourceManager.getString(R.string.swap_history_unknown_token))
    }
}
