package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.formatting.formatPercents
import io.novafoundation.nova.feature_account_api.data.mappers.mapChainToUi
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.swapRate
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.common.PriceImpactFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.model.SwapConfirmationDetailsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteFormatter
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal
import java.math.BigInteger

interface SwapConfirmationDetailsFormatter {

    suspend fun format(quote: SwapQuote, slippage: Fraction): SwapConfirmationDetailsModel
}

class RealSwapConfirmationDetailsFormatter(
    private val chainRegistry: ChainRegistry,
    private val assetIconProvider: AssetIconProvider,
    private val tokenRepository: TokenRepository,
    private val swapRouteFormatter: SwapRouteFormatter,
    private val swapRateFormatter: SwapRateFormatter,
    private val priceImpactFormatter: PriceImpactFormatter,
    private val executionTimeFormatter: SwapExecutionTimeFormatter,
    private val amountFormatter: AmountFormatter,
    private val resourceManager: ResourceManager,
) : SwapConfirmationDetailsFormatter {

    override suspend fun format(quote: SwapQuote, slippage: Fraction): SwapConfirmationDetailsModel {
        val assetIn = quote.assetIn
        val assetOut = quote.assetOut
        val hasExternalStep = quote.hasExternalStep

        return SwapConfirmationDetailsModel(
            assets = SwapAssetsView.Model(
                assetIn = formatAssetDetails(quote.amountIn, hasExternalStep),
                assetOut = formatAssetDetails(quote.amountOut, hasExternalStep, estimated = hasExternalStep)
            ),
            rate = formatRate(quote.swapRate(), assetIn, assetOut),
            priceDifference = formatPriceDifference(quote.priceImpact),
            slippage = if (hasExternalStep) null else slippage.formatPercents(),
            swapRouteModel = swapRouteFormatter.formatSwapRoute(quote),
            estimatedExecutionTime = executionTimeFormatter.format(quote.executionEstimate)
        )
    }

    private suspend fun formatAssetDetails(
        asset: ChainAssetWithAmount,
        hasExternalStep: Boolean,
        estimated: Boolean = false,
    ): SwapAssetView.Model {
        val chainAsset = asset.chainAsset
        val chain = chainRegistry.getChain(chainAsset.chainId)
        val amount = formatAmount(chainAsset, asset.amount, estimated)

        return SwapAssetView.Model(
            assetIcon = assetIconProvider.getAssetIconOrFallback(chainAsset),
            amount = amount,
            chainUi = mapChainToUi(chain),
            iconSizeDp = if (hasExternalStep) 48 else 40,
            networkIconSizeDp = if (hasExternalStep) 16 else 12,
            iconInsetDp = if (hasExternalStep) 1 else 0,
        )
    }

    private fun formatRate(rate: BigDecimal, assetIn: Chain.Asset, assetOut: Chain.Asset): String {
        return swapRateFormatter.format(rate, assetIn, assetOut)
    }

    private fun formatPriceDifference(priceDifference: Fraction): CharSequence? {
        return priceImpactFormatter.format(priceDifference)
    }

    private suspend fun formatAmount(chainAsset: Chain.Asset, amount: BigInteger, estimated: Boolean): AmountModel {
        val token = tokenRepository.getToken(chainAsset)
        val model = amountFormatter.formatAmountToAmountModel(amount, token, AmountConfig(includeZeroFiat = false, estimatedFiat = true))
        if (!estimated) return model

        return model.copy(token = resourceManager.getString(R.string.swap_history_estimated_amount, model.token))
    }
}
