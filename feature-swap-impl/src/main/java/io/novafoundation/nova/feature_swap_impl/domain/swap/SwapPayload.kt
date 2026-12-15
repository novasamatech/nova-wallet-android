package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.createAggregated
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount

data class SwapPayload(
    val fee: SwapFee,
    val swapQuote: SwapQuote,
    val slippage: Fraction,
    val metaAccountId: Long,
    val dustCheckFee: SwapDustCheckFee = SwapDustCheckFee.QuoteFee,
) {

    val amountIn: ChainAssetWithAmount = swapQuote.amountIn

    val amountOut: ChainAssetWithAmount = swapQuote.amountOut
}

internal fun SwapPayload.reviewedSwapLimit(): SwapLimit {
    val firstLimit = fee.segments.first().operation.estimatedSwapLimit
    val lastSegment = fee.segments.last()

    return when (val limit = SwapLimit.createAggregated(firstLimit, lastSegment.operation.estimatedSwapLimit)) {
        is SwapLimit.SpecifiedIn -> limit.copy(amountOutQuote = swapQuote.planksOut, amountOutMin = lastSegment.netFlow.amountOutMin)
        is SwapLimit.SpecifiedOut -> limit.copy(amountOut = swapQuote.planksOut)
    }
}

internal fun SwapQuote.endsWithSingleExternalExchange(): Boolean {
    val path = quotedPath.path
    return path.lastOrNull()?.edge?.exchangeType == SwapExchangeType.EXCHANGER_A &&
        path.dropLast(1).all { it.edge is OnChainSwapEdge }
}
