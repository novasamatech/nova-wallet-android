package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.formatHistoryFeeTotal
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.hasNetworkFees
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.networkFeeRequests
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.toFiatOrNull
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import javax.inject.Inject

internal class SwapHistoryAmountsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val tokenFormatter: TokenFormatter,
    private val fiatFormatter: FiatFormatter,
    private val historyFormatter: SwapHistoryFormatter,
    private val assetsFormatter: SwapRecordAssetsFormatter,
) {

    fun requests(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): List<SwapHistoryPriceSource.Request> {
        val timestamp = record.createdAt ?: return emptyList()
        val assets = buildSet {
            add(record.assetIn)
            add(record.assetOut)
            if (record.receive is SwapHistoryReceive.Refunded) add(refundAsset(record))
        }
        val amountRequests = assets.mapNotNull { id ->
            chains[id.chainId]?.assetsById?.get(id.assetId)?.let { asset ->
                SwapHistoryPriceSource.Request(asset = asset, timestampMillis = timestamp)
            }
        }
        return (amountRequests + record.networkFeeRequests(chains)).distinct()
    }

    fun amount(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): AmountModel {
        val receive = record.receive
        val terminalWithoutAmount = record.status in listOf(SwapHistoryRecord.Status.COMPLETED, SwapHistoryRecord.Status.REFUNDED) &&
            receive !is SwapHistoryReceive.Received && receive !is SwapHistoryReceive.Refunded
        if (terminalWithoutAmount) return AmountModel(token = "—", fiat = null)

        return when (receive) {
            is SwapHistoryReceive.Estimated -> formatAmount(record, receive.amount, record.assetOut, chains, prices, estimated = true)
            is SwapHistoryReceive.Received -> formatAmount(record, receive.amount, record.assetOut, chains, prices, credit = true)
            is SwapHistoryReceive.Refunded -> formatAmount(record, receive.amount, refundAsset(record), chains, prices, credit = true)
            SwapHistoryReceive.Unknown -> AmountModel(
                token = historyFormatter.formatAmount(record, chains),
                fiat = fiat(record, record.pay.amount, record.assetIn, chains, prices),
            )
        }
    }

    fun assets(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): SwapAssetsView.Model? {
        val model = assetsFormatter.format(
            record = record,
            chains = chains,
            payToken = token(record, record.assetIn, chains, prices),
            receiveToken = token(record, record.assetOut, chains, prices),
            receivedSign = AmountSign.NONE,
        ) ?: return null
        val received = record.receive
        val outputColor = if (received is SwapHistoryReceive.Received && received.amount.isPositive) R.color.text_positive else R.color.text_primary
        return SwapAssetsView.Model(
            assetIn = card(model.assetIn, R.color.text_primary),
            assetOut = card(model.assetOut, outputColor),
        )
    }

    fun fee(
        record: SwapHistoryRecord,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): FeeDisplay? {
        if (!record.hasNetworkFees) return null
        return FeeDisplay(
            title = fiatFormatter.formatHistoryFeeTotal(record = record, prices = prices, resourceManager = resourceManager),
            subtitle = null,
        )
    }

    private fun formatAmount(
        record: SwapHistoryRecord,
        amount: BigDecimal,
        asset: FullChainAssetId,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
        estimated: Boolean = false,
        credit: Boolean = false,
    ): AmountModel {
        val sign = if (credit && amount.isPositive) AmountSign.POSITIVE else AmountSign.NONE
        val config = TokenConfig(tokenAmountSign = sign, useAbbreviation = false)
        val formatted = tokenFormatter.formatToken(amount, historyFormatter.symbol(asset, chains), config)
        return AmountModel(
            token = if (estimated) resourceManager.getString(R.string.swap_history_estimated_amount, formatted) else formatted,
            fiat = fiat(record, amount, asset, chains, prices),
        )
    }

    private fun fiat(
        record: SwapHistoryRecord,
        amount: BigDecimal,
        asset: FullChainAssetId,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): CharSequence? {
        val token = token(record, asset, chains, prices) ?: return null
        val value = token.toFiatOrNull(amount) ?: return null
        return fiatFormatter.formatFiat(value, token.currency)
    }

    private fun token(
        record: SwapHistoryRecord,
        asset: FullChainAssetId,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): HistoricalToken? {
        val timestamp = record.createdAt ?: return null
        val chainAsset = chains[asset.chainId]?.assetsById?.get(asset.assetId) ?: return null
        return prices[SwapHistoryPriceSource.Request(asset = chainAsset, timestampMillis = timestamp)]
    }

    private fun refundAsset(record: SwapHistoryRecord): FullChainAssetId = record.steps.lastOrNull()?.assetIn?.id ?: record.assetIn

    private fun card(model: SwapAssetView.Model, color: Int) = SwapAssetView.Model(
        assetIcon = model.assetIcon,
        amount = model.amount,
        chainUi = model.chainUi,
        amountTextColorRes = color,
        iconSizeDp = 48,
        networkIconSizeDp = 16,
        iconInsetDp = 1,
    )
}
