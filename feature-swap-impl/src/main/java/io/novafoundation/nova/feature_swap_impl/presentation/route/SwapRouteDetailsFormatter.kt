package io.novafoundation.nova.feature_swap_impl.presentation.route

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.presentation.fallbackIcon
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.allBasicFees
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.totalFeeInFiat
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdown
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteContent
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel
import io.novafoundation.nova.feature_swap_impl.presentation.route.view.TokenAmountModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject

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
            val display = segment.operation.constructDisplayData(segment.netFlow)
            val stepFee = formatStepFee(segment, prices.segments[index])
            when (display) {
                is AtomicOperationDisplayData.Swap -> {
                    val from = amount(display.from)
                    val to = amount(display.to)
                    listOf(swapItem(index, from, to, stepFee))
                }
                is AtomicOperationDisplayData.Transfer -> {
                    val from = amount(display.from.withAmount(display.amount))
                    val destination = chainRegistry.getChain(display.to.chainId)
                    listOf(transferItem(index, from, destination.name, stepFee))
                }
                is AtomicOperationDisplayData.Exchange -> {
                    val (destination, output) = chainRegistry.chainWithAsset(display.to.chainAssetId)
                    val recipient = accountRepository.getMetaAccount(metaAccountId).addressIn(destination)
                    exchangeItems(
                        index = index,
                        provider = display.providerName,
                        from = amount(display.from),
                        to = Amount(
                            network = destination.name,
                            asset = output,
                            value = output.amountFromPlanks(display.to.amount),
                            estimated = true,
                        ),
                        fee = stepFee,
                        recipient = recipient,
                    )
                }
            }
        }
    }

    internal fun formatHistory(history: SwapHistoryBreakdown?): SwapRouteContent {
        if (history == null) return SwapRouteContent(items = emptyList(), showProviderTerms = false)

        return SwapRouteContent(
            items = format(history.record, history.chains, history.tokens, history.firstStep, history.lastStep),
            showProviderTerms = history.record.steps[history.lastStep] is SwapHistoryStep.ExchangerA,
        )
    }

    internal fun format(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        prices: Map<FullChainAssetId, HistoricalToken>,
        firstStep: Int = 0,
        lastStep: Int = record.steps.lastIndex,
    ): List<SwapRouteItemModel> = record.steps.flatMapIndexed { index, step ->
        if (index !in firstStep..lastStep) return@flatMapIndexed emptyList()
        val pay = record.stepPay(index)
        val from = Amount(
            network = chains[step.assetIn.id.chainId]?.name ?: step.assetIn.id.chainId,
            asset = step.assetIn.chainAsset,
            value = when (pay) {
                is SwapHistoryPay.Known -> pay.amount
                SwapHistoryPay.Unknown -> null
            },
            estimated = pay is SwapHistoryPay.Estimated,
        )
        val destination = chains[step.assetOut.id.chainId]?.name ?: step.assetOut.id.chainId
        val fee = historyFee(step, chains, prices)
        val to = receivedAmount(destination, step.assetOut.chainAsset, record.stepReceive(index))
        when (step) {
            is SwapHistoryStep.OnChain -> {
                val transfer = step.route.first().exchangeType == SwapExchangeType.CROSS_CHAIN
                if (transfer) listOf(transferItem(index, from, destination, fee)) else listOf(swapItem(index, from, to, fee))
            }
            is SwapHistoryStep.ExchangerA -> exchangeItems(
                index = index,
                provider = ExchangerAAssetExchange.DISPLAY_NAME,
                from = from,
                to = to,
                fee = fee,
                recipient = record.externalExecution?.payoutAddress,
            )
        }
    }

    private fun formatStepFee(segment: SwapFee.SwapSegment, fiat: FiatAmount?): String {
        val amount = fiat?.let { fiatFormatter.formatFiat(it.price, it.currency) } ?: segment.fee.allBasicFees()
            .groupBy { it.asset.fullId }
            .values.joinToString(" + ") { fees ->
                tokenFormatter.formatToken(fees.sumOf { it.displayAmount }, fees.first().asset)
            }
        return resourceManager.getString(R.string.common_fee_with_label, amount)
    }

    private fun historyFee(
        step: SwapHistoryStep,
        chains: Map<ChainId, Chain>,
        prices: Map<FullChainAssetId, HistoricalToken>,
    ): String? {
        if (step.networkFees.isEmpty()) return null
        val amounts = step.networkFees.map { it.amount }
        val fiat = amounts.totalFeeInFiat(prices)
        val amount = fiat?.let { fiatFormatter.formatFiat(it.price, it.currency) } ?: amounts
            .groupBy { it.chainAssetId }
            .entries.joinToString(" + ") { (id, fees) ->
                val asset = chains[id.chainId]?.assetsById?.get(id.assetId) ?: return@joinToString "—"
                tokenFormatter.formatToken(fees.sumOf { it.amount }, asset)
            }
        val isEstimated = step.networkFees.any { it.isEstimated }
        val formatted = if (isEstimated) resourceManager.getString(R.string.swap_history_estimated_amount, amount) else amount
        return resourceManager.getString(R.string.common_fee_with_label, formatted)
    }

    private suspend fun amount(amount: ChainAssetIdWithAmount): Amount {
        val (chain, asset) = chainRegistry.chainWithAsset(amount.chainAssetId)
        return Amount(network = chain.name, asset = asset, value = asset.amountFromPlanks(amount.amount), estimated = false)
    }

    private fun receivedAmount(destination: String, asset: Chain.Asset?, receive: SwapHistoryReceive): Amount {
        val value = when (receive) {
            is SwapHistoryReceive.Estimated -> receive.amount
            is SwapHistoryReceive.Received -> receive.amount
            is SwapHistoryReceive.Refunded, SwapHistoryReceive.Unknown -> null
        }
        return Amount(network = destination, asset = asset, value = value, estimated = receive is SwapHistoryReceive.Estimated)
    }

    private fun transferItem(index: Int, from: Amount, destination: String, fee: String?) = SwapRouteItemModel.Transfer(
        id = index,
        amount = tokenAmount(from),
        detail = fee,
        originChainName = from.network,
        destinationChainName = destination,
    )

    private fun swapItem(index: Int, from: Amount, to: Amount, fee: String?) = SwapRouteItemModel.Swap(
        id = index,
        title = resourceManager.getString(R.string.swap_route_segment_swap_title),
        amountFrom = tokenAmount(from),
        amountTo = tokenAmount(to),
        detail = fee,
        chain = if (from.network == to.network) from.network else "${from.network} → ${to.network}",
    )

    private fun tokenAmount(amount: Amount): TokenAmountModel {
        val asset = amount.asset ?: return TokenAmountModel(
            amount = resourceManager.getString(R.string.swap_history_unknown_token),
            tokenIcon = AssetIconProvider.fallbackIcon,
        )
        val formatted = amount.value?.let { tokenFormatter.formatToken(it, asset.symbol, TokenConfig(useAbbreviation = false)) }
        val label = when {
            formatted == null -> "— ${asset.symbol.value}"
            amount.estimated -> resourceManager.getString(R.string.swap_history_estimated_amount, formatted)
            else -> formatted.toString()
        }
        return TokenAmountModel(amount = label, tokenIcon = assetIconProvider.getAssetIconOrFallback(asset))
    }

    private fun exchangeItems(
        index: Int,
        provider: String,
        from: Amount,
        to: Amount,
        fee: String?,
        recipient: String?,
    ): List<SwapRouteItemModel> {
        val input = tokenAmount(from)
        val output = tokenAmount(to)
        val recipientLabel = recipient?.let { resourceManager.getString(R.string.swap_route_recipient, it.ellipsizeMiddle(4)) }

        return listOf(
            SwapRouteItemModel.Transfer(
                id = index,
                amount = input,
                detail = fee,
                originChainName = from.network,
                destinationChainName = provider,
            ),
            SwapRouteItemModel.Swap(
                id = index + 1,
                title = resourceManager.getString(R.string.swap_route_segment_swap_title),
                amountFrom = input,
                amountTo = output,
                detail = rate(from, to),
                chain = provider,
            ),
            SwapRouteItemModel.Transfer(
                id = index + 2,
                amount = output,
                detail = recipientLabel,
                originChainName = provider,
                destinationChainName = to.network,
                fullRecipient = recipient,
            ),
        )
    }

    private fun rate(from: Amount, to: Amount): String? {
        val input = from.asset ?: return null
        val output = to.asset ?: return null
        val paid = from.value?.takeIf { it.isPositive } ?: return null
        val received = to.value ?: return null
        return swapRateFormatter.format(received.divide(paid, MathContext.DECIMAL128), input, output, isEstimate = from.estimated || to.estimated)
    }

    private class Amount(
        val network: String,
        val asset: Chain.Asset?,
        val value: BigDecimal?,
        val estimated: Boolean,
    )
}
