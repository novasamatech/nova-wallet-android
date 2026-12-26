package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.formatting.formatPercents
import io.novafoundation.nova.feature_account_api.data.mappers.mapChainToUi
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.rateAgainst
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.executionEstimate
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.routeIds
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chainsById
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
import java.math.BigInteger

interface SwapConfirmationDetailsFormatter {

    suspend fun format(quote: SwapQuote, slippage: Fraction): SwapConfirmationDetailsModel

    suspend fun formatReviewed(operation: SwapOperationPayload): SwapConfirmationDetailsModel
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
        return format(
            amountIn = quote.amountIn,
            amountOut = quote.amountOut,
            hasExternalStep = quote.hasExternalStep,
            priceImpact = quote.priceImpact,
            slippage = slippage,
            route = swapRouteFormatter.formatSwapRoute(quote),
            estimate = quote.executionEstimate,
        )
    }

    // The confirmed amounts are available before the live route can be reconstructed.
    override suspend fun formatReviewed(operation: SwapOperationPayload): SwapConfirmationDetailsModel {
        val quote = operation.quote
        val route = quote.routeIds()
        return format(
            amountIn = chainRegistry.asset(quote.assetIn.fullChainAssetId).withAmount(quote.amountIn),
            amountOut = chainRegistry.asset(quote.assetOut.fullChainAssetId).withAmount(quote.amountOut),
            hasExternalStep = route.any { it.exchangeType == SwapExchangeType.EXCHANGER_A },
            priceImpact = quote.priceImpact.fractions,
            slippage = operation.slippage.fractions,
            route = route.takeIf { it.isNotEmpty() }?.toRouteModel(chainRegistry.chainsById()),
            estimate = quote.executionEstimate(),
        )
    }

    private suspend fun format(
        amountIn: ChainAssetWithAmount,
        amountOut: ChainAssetWithAmount,
        hasExternalStep: Boolean,
        priceImpact: Fraction,
        slippage: Fraction,
        route: SwapRouteModel?,
        estimate: SwapExecutionEstimate?,
    ): SwapConfirmationDetailsModel {
        return SwapConfirmationDetailsModel(
            assets = SwapAssetsView.Model(
                assetIn = formatAssetDetails(amountIn, hasExternalStep),
                assetOut = formatAssetDetails(amountOut, hasExternalStep, estimated = hasExternalStep)
            ),
            rate = swapRateFormatter.format(amountIn rateAgainst amountOut, amountIn.chainAsset, amountOut.chainAsset),
            priceDifference = priceImpactFormatter.format(priceImpact),
            slippage = if (hasExternalStep) null else slippage.formatPercents(),
            swapRouteModel = route,
            estimatedExecutionTime = executionTimeFormatter.format(estimate)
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

    private suspend fun formatAmount(chainAsset: Chain.Asset, amount: BigInteger, estimated: Boolean): AmountModel {
        val token = tokenRepository.getToken(chainAsset)
        val model = amountFormatter.formatAmountToAmountModel(amount, token, AmountConfig(includeZeroFiat = false, estimatedFiat = true))
        if (!estimated) return model

        return model.copy(token = resourceManager.getString(R.string.swap_history_estimated_amount, model.token))
    }
}
