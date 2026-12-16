package io.novafoundation.nova.feature_swap_impl.presentation.route

import javax.inject.Inject
import java.math.MathContext
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_api.domain.model.allBasicFees
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel
import io.novafoundation.nova.feature_swap_impl.presentation.route.view.TokenAmountModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset

class SwapRouteDetailsFormatter @Inject constructor(
    private val tokenFormatter: TokenFormatter,
    private val fiatFormatter: FiatFormatter,
    private val swapInteractor: SwapInteractor,
    private val accountRepository: AccountRepository,
    private val swapRateFormatter: SwapRateFormatter,
    private val chainRegistry: ChainRegistry,
    private val assetIconProvider: AssetIconProvider,
    private val resourceManager: ResourceManager,
) {

    suspend fun format(fee: SwapFee, metaAccountId: Long): List<SwapRouteItemModel> {
        val prices = swapInteractor.calculateFeePrices(fee)

        return fee.segments.flatMapIndexed { index, segment ->
            val displayData = segment.operation.constructDisplayData(segment.netFlow)
            val stepFee = formatStepFee(segment, prices.segments[index])
            when (displayData) {
                is AtomicOperationDisplayData.Swap -> swapItem(
                    id = index,
                    title = resourceManager.getString(R.string.swap_route_segment_swap_title),
                    from = displayData.from,
                    to = displayData.to,
                    detail = stepFee
                ).let(::listOf)
                is AtomicOperationDisplayData.Exchange -> exchangeItems(displayData, index, stepFee, metaAccountId)
                is AtomicOperationDisplayData.Transfer -> listOf(displayData.toUi(stepFee, index))
            }
        }
    }

    private fun formatStepFee(segment: SwapFee.SwapSegment, fiat: FiatAmount?): String {
        val amount = fiat?.let { fiatFormatter.formatFiat(it.price, it.currency) } ?: formatTokenFees(segment)
        return resourceManager.getString(R.string.common_fee_with_label, amount)
    }

    private fun formatTokenFees(segment: SwapFee.SwapSegment): String {
        return segment.fee.allBasicFees()
            .groupBy { it.asset.fullId }
            .values.joinToString(" + ") { fees ->
                tokenFormatter.formatToken(fees.sumOf { it.amount }, fees.first().asset)
            }
    }

    private suspend fun AtomicOperationDisplayData.Transfer.toUi(fee: String, id: Int): SwapRouteItemModel.Transfer {
        val (chainFrom, assetFrom) = chainRegistry.chainWithAsset(from)
        val assetFromIcon = assetIconProvider.getAssetIconOrFallback(assetFrom)

        val chainTo = chainRegistry.getChain(to.chainId)

        return SwapRouteItemModel.Transfer(
            id = id,
            amount = tokenAmount(assetFrom, assetFromIcon, amount),
            detail = fee,
            originChainName = chainFrom.name,
            destinationChainName = chainTo.name
        )
    }

    private suspend fun swapItem(
        id: Int,
        title: String,
        from: ChainAssetIdWithAmount,
        to: ChainAssetIdWithAmount,
        detail: String
    ): SwapRouteItemModel.Swap {
        val (chainFrom, assetFrom) = chainRegistry.chainWithAsset(from.chainAssetId)
        val assetFromIcon = assetIconProvider.getAssetIconOrFallback(assetFrom)

        val (chainTo, assetTo) = chainRegistry.chainWithAsset(to.chainAssetId)
        val assetToIcon = assetIconProvider.getAssetIconOrFallback(assetTo)

        return SwapRouteItemModel.Swap(
            id = id,
            title = title,
            amountFrom = tokenAmount(assetFrom, assetFromIcon, from.amount),
            amountTo = tokenAmount(assetTo, assetToIcon, to.amount),
            detail = detail,
            chain = if (chainFrom.id == chainTo.id) chainFrom.name else "${chainFrom.name} → ${chainTo.name}"
        )
    }

    private fun tokenAmount(asset: Chain.Asset, icon: Icon, amount: Balance): TokenAmountModel = TokenAmountModel(
        amount = tokenFormatter.formatToken(amount, asset, TokenConfig(useAbbreviation = false)).toString(),
        tokenIcon = icon,
    )

    private suspend fun exchangeItems(
        exchange: AtomicOperationDisplayData.Exchange,
        index: Int,
        fee: String,
        metaAccountId: Long,
    ): List<SwapRouteItemModel> {
        val (source, input) = chainRegistry.chainWithAsset(exchange.from.chainAssetId)
        val (destination, output) = chainRegistry.chainWithAsset(exchange.to.chainAssetId)
        val inputIcon = assetIconProvider.getAssetIconOrFallback(input)
        val outputIcon = assetIconProvider.getAssetIconOrFallback(output)
        val received = tokenFormatter.formatToken(exchange.to.amount, output, TokenConfig(useAbbreviation = false))
        val estimated = resourceManager.getString(R.string.swap_history_estimated_amount, received)
        val inputAmount = input.amountFromPlanks(exchange.from.amount)
        val rate = if (inputAmount.isPositive) {
            val outputAmount = output.amountFromPlanks(exchange.to.amount)
            swapRateFormatter.format(outputAmount.divide(inputAmount, MathContext.DECIMAL128), input, output)
        } else {
            "—"
        }
        val recipient = accountRepository.getMetaAccount(metaAccountId).addressIn(destination)
        val recipientLabel = recipient?.let { resourceManager.getString(R.string.swap_route_recipient, it.ellipsizeMiddle(4)) }

        return listOf(
            SwapRouteItemModel.Transfer(
                id = index,
                amount = tokenAmount(input, inputIcon, exchange.from.amount),
                detail = fee,
                originChainName = source.name,
                destinationChainName = exchange.providerName,
            ),
            SwapRouteItemModel.Swap(
                id = index + 1,
                title = resourceManager.getString(R.string.swap_route_segment_swap_title),
                amountFrom = tokenAmount(input, inputIcon, exchange.from.amount),
                amountTo = TokenAmountModel(amount = estimated, tokenIcon = outputIcon),
                detail = rate,
                chain = exchange.providerName,
            ),
            SwapRouteItemModel.Transfer(
                id = index + 2,
                amount = TokenAmountModel(amount = estimated, tokenIcon = outputIcon),
                detail = recipientLabel,
                originChainName = exchange.providerName,
                destinationChainName = destination.name,
                fullRecipient = recipient,
            ),
        )
    }
}
