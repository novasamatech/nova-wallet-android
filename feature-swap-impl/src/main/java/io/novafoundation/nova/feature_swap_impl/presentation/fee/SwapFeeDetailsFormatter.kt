package io.novafoundation.nova.feature_swap_impl.presentation.fee

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.formatHistoryFeeTotal
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteStop
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdown
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapFeeModel
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapSegmentFeeModel
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapSegmentFeeModel.FeeOperationModel
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapSegmentFeeModel.SwapComponentFeeModel
import io.novafoundation.nova.feature_wallet_api.domain.model.TokenBase
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.math.BigInteger
import javax.inject.Inject

internal class SwapFeeDetailsFormatter @Inject constructor(
    private val swapInteractor: SwapInteractor,
    private val chainRegistry: ChainRegistry,
    private val resourceManager: ResourceManager,
    private val amountFormatter: AmountFormatter,
    private val tokenFormatter: TokenFormatter,
    private val fiatFormatter: FiatFormatter,
    private val swapFeeFormatter: SwapFeeFormatter,
) {

    suspend fun format(fee: SwapFee): SwapFeeModel {
        val prices = swapInteractor.calculateFeePrices(fee)
        val segments = fee.segments.map { segment ->
            val operation = segment.operation.constructDisplayData(segment.netFlow)
            val components = segment.fee.constructDisplayData().components.map { component ->
                val fees = component.fees.map {
                    feeDisplay(it.displayAmount, it.asset, prices.tokens[it.asset.fullId], estimated = false)
                }
                SwapComponentFeeModel(label = component.type.formatLabel(), individualFees = fees)
            }
            SwapSegmentFeeModel(operation = operation.toFeeOperationModel(), feeComponents = components)
        }
        return SwapFeeModel(total = swapFeeFormatter.formatTotalFee(prices.total), segments = segments)
    }

    fun formatHistory(history: SwapHistoryBreakdown): SwapFeeModel {
        val segments = history.feeRecord.steps.map { step ->
            val components = step.networkFees.groupBy { it.type }.map { (type, fees) ->
                val displays = fees.map { fee ->
                    val (id, amount) = fee.amount
                    val asset = history.chains[id.chainId]?.assetsById?.get(id.assetId)
                    feeDisplay(amount, asset, history.tokens[id], estimated = fee.isEstimated)
                }
                SwapComponentFeeModel(label = type.formatLabel(), individualFees = displays)
            }
            SwapSegmentFeeModel(operation = step.toFeeOperationModel(history.chains), feeComponents = components)
        }
        val total = fiatFormatter.formatHistoryFeeTotal(record = history.feeRecord, prices = history.prices, resourceManager = resourceManager)
        return SwapFeeModel(total = total, segments = segments)
    }

    private fun feeDisplay(amount: BigInteger, asset: Chain.Asset?, token: TokenBase?, estimated: Boolean): FeeDisplay {
        if (asset == null) return FeeDisplay(title = "—", subtitle = null)

        val priced = token?.takeIf { it.coinRate != null }?.let { amountFormatter.formatAmountToAmountModel(amount, it) }
        val value = priced?.token ?: tokenFormatter.formatToken(amount, asset)
        val title = if (estimated) resourceManager.getString(R.string.swap_history_estimated_amount, value) else value
        return FeeDisplay(title = title, subtitle = priced?.fiat)
    }

    private fun SwapFeeType.formatLabel(): String {
        return when (this) {
            SwapFeeType.NETWORK -> resourceManager.getString(R.string.network_fee)
            SwapFeeType.CROSS_CHAIN -> resourceManager.getString(R.string.wallet_send_cross_chain_fee)
        }
    }

    private suspend fun AtomicOperationDisplayData.toFeeOperationModel(): FeeOperationModel {
        suspend fun stop(id: ChainId) = chainRegistry.getChain(id).toRouteStop()

        return when (this) {
            is AtomicOperationDisplayData.Swap -> swap(stop(from.chainAssetId.chainId))
            is AtomicOperationDisplayData.Exchange -> transfer(stop(from.chainAssetId.chainId), SwapRouteModel.Stop(name = providerName))
            is AtomicOperationDisplayData.Transfer -> transfer(stop(from.chainId), stop(to.chainId))
        }
    }

    private fun SwapHistoryStep.toFeeOperationModel(chains: Map<ChainId, Chain>): FeeOperationModel {
        fun stop(id: ChainId) = chains[id]?.toRouteStop() ?: SwapRouteModel.Stop(name = id)

        val origin = stop(assetIn.id.chainId)
        return when (this) {
            is SwapHistoryStep.ExchangerA -> transfer(origin, SwapRouteModel.Stop(name = ExchangerAAssetExchange.DISPLAY_NAME))
            is SwapHistoryStep.OnChain -> {
                if (route.first().exchangeType == SwapExchangeType.CROSS_CHAIN) transfer(origin, stop(assetOut.id.chainId)) else swap(origin)
            }
        }
    }

    private fun swap(chain: SwapRouteModel.Stop) = FeeOperationModel(
        label = resourceManager.getString(R.string.swap_route_segment_swap_title),
        swapRoute = SwapRouteModel(stops = listOf(chain)),
    )

    private fun transfer(from: SwapRouteModel.Stop, to: SwapRouteModel.Stop) = FeeOperationModel(
        label = resourceManager.getString(R.string.swap_route_segment_transfer_title),
        swapRoute = SwapRouteModel(stops = listOf(from, to)),
    )
}
