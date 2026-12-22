package io.novafoundation.nova.feature_swap_api.presentation.model

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import android.os.Parcelable
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import kotlinx.parcelize.Parcelize
import java.math.BigInteger

/** An immutable, restorable snapshot of the operation the user reviewed. No services or mutable form state. */
@Parcelize
data class SwapOperationPayload(
    val metaAccountId: Long,
    val quote: SwapQuotePayload,
    val slippage: Double,
    val fee: SwapFeePayload,
    val returnToTab: Boolean,
    val dustCheckFee: SwapDustCheckFeePayload = SwapDustCheckFeePayload.QuoteFee,
    val start: SwapStartPayload = SwapStartPayload.New,
) : Parcelable

sealed interface SwapDustCheckFeePayload : Parcelable {

    @Parcelize
    data object QuoteFee : SwapDustCheckFeePayload

    @Parcelize
    data class MaxFeeWithMargin(val amount: BigInteger) : SwapDustCheckFeePayload
}

@Parcelize
data class SwapQuotePayload(
    val assetIn: AssetPayload,
    val assetOut: AssetPayload,
    val amountIn: BigInteger,
    val amountOut: BigInteger,
    val requestedAmount: BigInteger,
    val priceImpact: Double,
    val direction: SwapDirectionParcel,
    val route: List<SwapRouteEdgePayload>,
    val roughFeeIn: BigInteger,
    val roughFeeOut: BigInteger,
    val executionMillis: List<Long>?,
    val executionBufferMillis: Long,
    val depositMillis: Long? = null,
) : Parcelable {

    val simulation: ChangeNowSimulation
        get() = route.lastOrNull()?.simulation ?: ChangeNowSimulation.DISABLED
}

@Parcelize
data class SwapRouteEdgePayload(
    val assetIn: AssetPayload,
    val assetOut: AssetPayload,
    val exchange: Exchange,
    val pool: String?,
    val quotedAmount: BigInteger,
    val quote: BigInteger,
    val executionTime: SwapExecutionTimeRangePayload? = null,
    val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    val providerWarning: String? = null,
) : Parcelable {

    val exchangeType: SwapExchangeType
        get() = when (exchange) {
            is Exchange.OnChain -> exchange.type
            is Exchange.ExchangerA -> SwapExchangeType.EXCHANGER_A
        }

    sealed interface Exchange : Parcelable {

        @Parcelize
        data class OnChain(val type: SwapExchangeType) : Exchange {

            init {
                require(type != SwapExchangeType.EXCHANGER_A)
            }
        }

        @Parcelize
        data class ExchangerA(val payAssetId: Int, val receiveAssetId: Int) : Exchange
    }
}

@Parcelize
data class SwapExecutionTimeRangePayload(
    val minMillis: Long,
    val maxMillis: Long,
) : Parcelable

@Parcelize
data class SwapFeePayload(
    val segments: List<SwapFeeSegmentPayload>,
    val intermediateFees: SwapFeeAmountPayload,
    val maxAdditionalDeduction: BigInteger,
) : Parcelable

@Parcelize
data class SwapFeeSegmentPayload(
    val assetIn: AssetPayload,
    val assetOut: AssetPayload,
    val submissionFee: SwapFeeAmountPayload,
    val paidByAccount: List<SwapFeeAmountPayload>,
    val paidFromAmount: List<SwapFeeAmountPayload>,
    val serviceCommission: SwapFeeAmountPayload?,
    val displayComponents: List<SwapFeeComponentPayload>,
    val amountIn: BigInteger,
    val amountOut: BigInteger,
    val amountOutMin: BigInteger,
) : Parcelable

@Parcelize
data class SwapFeeAmountPayload(
    val asset: AssetPayload,
    val amount: BigInteger,
    val executingAccount: ByteArray? = null,
    val signingAccount: ByteArray? = null,
    val label: String? = null,
    val gas: SwapGasPayload? = null,
) : Parcelable

@Parcelize
data class SwapFeeComponentPayload(
    val crossChain: Boolean,
    val fees: List<SwapFeeAmountPayload>,
) : Parcelable
