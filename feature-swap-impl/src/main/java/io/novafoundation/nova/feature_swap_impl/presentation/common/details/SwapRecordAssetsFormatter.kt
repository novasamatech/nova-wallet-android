package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.data.mappers.mapChainToUi
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_wallet_api.domain.model.TokenBase
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.math.BigDecimal
import javax.inject.Inject

internal class SwapRecordAssetsFormatter @Inject constructor(
    private val assetIconProvider: AssetIconProvider,
    private val amountFormatter: AmountFormatter,
    private val tokenFormatter: TokenFormatter,
    private val resourceManager: ResourceManager,
) {

    fun format(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        payToken: TokenBase? = null,
        receiveToken: TokenBase? = null,
        receivedSign: AmountSign = AmountSign.POSITIVE,
    ): SwapAssetsView.Model? {
        val payChain = chains[record.assetIn.chainId] ?: return null
        val receiveChain = chains[record.assetOut.chainId] ?: return null
        val payAsset = payChain.assetsById[record.assetIn.assetId] ?: return null
        val receiveAsset = receiveChain.assetsById[record.assetOut.assetId] ?: return null
        val pay = record.pay
        val input = amount(pay.amount, payAsset, payToken, estimated = pay is SwapHistoryPay.Estimated)
        val output = when (val receive = record.receive) {
            is SwapHistoryReceive.Received -> amount(receive.amount, receiveAsset, receiveToken, sign = receivedSign)
            is SwapHistoryReceive.Estimated -> amount(receive.amount, receiveAsset, receiveToken, estimated = true)
            is SwapHistoryReceive.Refunded, SwapHistoryReceive.Unknown -> {
                // The refund belongs to the deposit asset. The pair still shows the original quote.
                if (record.status == SwapHistoryRecord.Status.COMPLETED) {
                    AmountModel(token = "—", fiat = null)
                } else {
                    amount(record.estimatedAmountOut, receiveAsset, receiveToken, estimated = true)
                }
            }
        }
        return SwapAssetsView.Model(
            assetIn = card(payChain, payAsset, input),
            assetOut = card(receiveChain, receiveAsset, output)
        )
    }

    private fun amount(
        amount: BigDecimal,
        asset: Chain.Asset,
        token: TokenBase?,
        estimated: Boolean = false,
        sign: AmountSign = AmountSign.NONE,
    ): AmountModel {
        val model = if (token == null) {
            val config = TokenConfig(tokenAmountSign = sign, useAbbreviation = false)
            AmountModel(token = tokenFormatter.formatToken(amount, asset.symbol, config), fiat = null)
        } else {
            val config = AmountConfig(includeZeroFiat = false, tokenAmountSign = sign, estimatedFiat = true)
            amountFormatter.formatAmountToAmountModel(amount, token, config)
        }
        if (!estimated) return model

        return model.copy(token = resourceManager.getString(R.string.swap_history_estimated_amount, model.token))
    }

    private fun card(chain: Chain, asset: Chain.Asset, amount: AmountModel) = SwapAssetView.Model(
        assetIcon = assetIconProvider.getAssetIconOrFallback(asset),
        amount = amount,
        chainUi = mapChainToUi(chain)
    )
}
