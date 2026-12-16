package io.novafoundation.nova.feature_swap_impl.presentation.common.fee

import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import javax.inject.Inject
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.formatter.FeeFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeStatus

class SwapFeeFormatter @Inject constructor(
    private val swapInteractor: SwapInteractor,
    private val fiatFormatter: FiatFormatter,
) : FeeFormatter<SwapFee, FeeDisplay> {

    override suspend fun formatFee(
        fee: SwapFee,
        configuration: FeeFormatter.Configuration,
        context: FeeFormatter.Context
    ): FeeDisplay {
        val prices = swapInteractor.calculateFeePrices(fee)
        return FeeDisplay(
            title = formatTotalFee(prices.total),
            subtitle = null
        )
    }

    fun formatTotalFee(total: FiatAmount?): CharSequence {
        if (total == null) return "—"

        return fiatFormatter.formatFiat(fiatAmount = total.price, currency = total.currency)
    }

    suspend fun formatConfirmedFee(fee: SwapFeePayload, chains: Map<ChainId, Chain>): CharSequence {
        val feesBySegment = fee.segments.map { segment ->
            val fees = listOf(segment.submissionFee) + segment.paidByAccount + segment.paidFromAmount
            fees.map { component ->
                val id = component.asset.fullChainAssetId
                val asset = chains[id.chainId]?.assetsById?.get(id.assetId) ?: return formatTotalFee(null)
                SubstrateFeeBase(amount = component.amount, asset = asset)
            }
        }
        return formatTotalFee(swapInteractor.calculateFeePrices(feesBySegment).total)
    }

    override suspend fun createLoadingStatus(): FeeStatus.Loading {
        return FeeStatus.Loading(visibleDuringProgress = true)
    }
}
