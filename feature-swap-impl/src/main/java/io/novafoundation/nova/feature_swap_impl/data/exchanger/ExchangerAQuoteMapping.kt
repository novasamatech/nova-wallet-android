package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.isNegative
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerANetworkFee
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAPayLimits
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import java.math.RoundingMode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal fun mapExchangerAQuoteRequest(args: ExchangerAQuoteArgs, amountConstraints: ExchangerAAmountConstraints): ExchangerAQuoteRequest {
    val assetIn = args.pair.assetIn
    val assetOut = args.pair.assetOut
    require(assetIn.fullId != assetOut.fullId) { "Exchanger A requires different assets" }

    val specifiedAsset = when (args.swapDirection) {
        SwapDirection.SPECIFIED_IN -> assetIn
        SwapDirection.SPECIFIED_OUT -> assetOut
    }
    val amountString = formatExchangerARequestAmount(specifiedAsset.withAmount(args.amount), amountConstraints)

    val from = ExchangerAAssetReference(chainId = assetIn.chainId, assetId = args.pair.remoteAssetInId)
    val to = ExchangerAAssetReference(chainId = assetOut.chainId, assetId = args.pair.remoteAssetOutId)
    return when (args.swapDirection) {
        SwapDirection.SPECIFIED_IN -> ExchangerAQuoteRequest.pay(from, to, amountString)
        SwapDirection.SPECIFIED_OUT -> ExchangerAQuoteRequest.receive(from, to, amountString)
    }
}

internal fun mapExchangerAQuote(
    remote: ExchangerAQuoteRemote,
    args: ExchangerAQuoteArgs,
    simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
): ExchangerAQuoteResult {
    val limits = mapLimits(remote.limits, args.pair.assetIn)
    return when (remote.kind) {
        "quote" -> mapQuote(remote, args, limits, simulation)
        "out_of_range" -> ExchangerAQuoteResult.OutOfRange(args, limits, mapLimitReason(remote.reason))
        else -> invalidQuote("kind")
    }
}

private fun mapQuote(
    remote: ExchangerAQuoteRemote,
    args: ExchangerAQuoteArgs,
    limits: ExchangerAPayLimits,
    simulation: ChangeNowSimulation,
): ExchangerAQuoteResult.Quote {
    val assetIn = args.pair.assetIn
    val assetOut = args.pair.assetOut
    val amountIn = parseExchangerAAmount(remote.payAmount, assetIn, "payAmount", allowZero = false)
    val amountOut = parseExchangerAAmount(remote.receiveAmount, assetOut, "receiveAmount", allowZero = false)
    if (args.swapDirection == SwapDirection.SPECIFIED_IN && amountIn != args.amount) invalidQuote("payAmount")
    if (amountIn < limits.min || limits.max?.let { amountIn > it } == true) invalidQuote("limits")
    val fees = remote.networkFees ?: invalidQuote("networkFees")

    return ExchangerAQuoteResult.Quote(
        args = args,
        limits = limits,
        amountIn = ChainAssetWithAmount(assetIn, amountIn),
        amountOut = ChainAssetWithAmount(assetOut, amountOut),
        depositFee = mapOptionalFee(fees.deposit, assetIn, "networkFees.deposit"),
        withdrawalFee = mapOptionalFee(fees.withdrawal, assetOut, "networkFees.withdrawal"),
        executionTime = remote.durationMinutes?.let(::mapExecutionTime),
        warning = remote.warning,
        simulation = simulation,
    )
}

private fun mapLimits(remote: ExchangerALimitsRemote?, asset: Chain.Asset): ExchangerAPayLimits {
    if (remote == null) invalidQuote("limits")
    val min = parseExchangerAAmount(remote.minPayAmount, asset, "limits.minPayAmount", allowZero = false, roundingMode = RoundingMode.CEILING)
    val max = remote.maxPayAmount?.let {
        parseExchangerAAmount(it, asset, "limits.maxPayAmount", allowZero = false, roundingMode = RoundingMode.FLOOR)
    }
    if (max != null && max < min) invalidQuote("limits")
    return ExchangerAPayLimits(min = min, max = max)
}

private fun mapLimitReason(reason: String?): ExchangerAQuoteResult.OutOfRange.Reason {
    return when (reason) {
        "below_minimum" -> ExchangerAQuoteResult.OutOfRange.Reason.BELOW_MINIMUM
        "above_maximum" -> ExchangerAQuoteResult.OutOfRange.Reason.ABOVE_MAXIMUM
        else -> invalidQuote("reason")
    }
}

private fun mapOptionalFee(raw: String?, asset: Chain.Asset, field: String): ExchangerANetworkFee? {
    if (raw == null) return null
    val amount = raw.toBigDecimalOrNull() ?: invalidQuote(field)
    if (amount.isNegative) invalidQuote(field)

    return ExchangerANetworkFee(chainAsset = asset, decimalAmount = amount)
}

private fun mapExecutionTime(remote: ExchangerADurationRemote): ClosedRange<Duration> {
    val min = remote.min ?: invalidQuote("durationMinutes.min")
    val max = remote.max ?: invalidQuote("durationMinutes.max")
    if (min < 0 || max < min) invalidQuote("durationMinutes")
    return min.minutes..max.minutes
}

private fun invalidQuote(field: String): Nothing {
    throw IOException("Invalid Exchanger A quote field: $field")
}
