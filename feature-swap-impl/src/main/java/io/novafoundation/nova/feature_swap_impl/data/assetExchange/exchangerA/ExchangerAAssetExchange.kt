package io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerAGraphEdge
import java.net.SocketTimeoutException
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionCorrection
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationSubmissionArgs
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationArgs
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee.SwapSegment.SegmentNetFlow
import io.novafoundation.nova.feature_swap_impl.domain.SwapDepositFeeEstimator
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.common.utils.graph.Path
import io.novafoundation.nova.common.utils.graph.WeightedEdge
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerACatalogue
import io.novafoundation.nova.feature_swap_api.domain.model.ReQuoteTrigger
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.QuotableEdge
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.QuotedAmounts
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.AssetExchange
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.FeePaymentProviderOverride
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerASource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAQuoteRepository
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountPrecisionExceeded
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import javax.inject.Inject

class ExchangerAAssetExchange @Inject internal constructor(
    private val catalogue: ExchangerACatalogue,
    private val quotes: ExchangerAQuoteRepository,
    private val constraints: ExchangerAAmountConstraints,
    private val source: ExchangerASource,
    private val depositFees: SwapDepositFeeEstimator,
) : AssetExchange.External {

    companion object {
        internal const val DISPLAY_NAME = "ChangeNOW"
    }

    override val exchangeType = SwapExchangeType.EXCHANGER_A

    override fun amountInputConstraints(asset: Chain.Asset) = constraints.forAsset(asset)

    override suspend fun sync() = Unit

    override suspend fun availableDirectSwapConnections(): List<SwapGraphEdge> = request {
        val kind = try {
            source.requireRegionAccess()
            SwapRestrictionKind.NONE
        } catch (_: SwapRegionUnavailableException) {
            SwapRestrictionKind.REGION
        }
        val restriction = MutableStateFlow(kind)
        catalogue.availablePairs().map { ExchangerAEdge(it, restriction) }
    }

    override fun feePaymentOverrides(): List<FeePaymentProviderOverride> = emptyList()

    override fun runSubscriptions(metaAccount: MetaAccount) = emptyFlow<ReQuoteTrigger>()

    private suspend fun <T> request(block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (refusal: SwapRegionUnavailableException) {
        throw refusal
    } catch (precision: ExchangerAAmountPrecisionExceeded) {
        throw QuoteProviderException.AmountPrecisionExceeded(precision.constraints)
    } catch (error: Exception) {
        throw QuoteProviderException.Unavailable(error)
    }

    private inner class ExchangerAEdge(
        override val pair: ExchangerASwapPair,
        private val restriction: MutableStateFlow<SwapRestrictionKind>
    ) : ExchangerAGraphEdge {

        override val restrictionKind: StateFlow<SwapRestrictionKind> = restriction

        override val exchangeType = this@ExchangerAAssetExchange.exchangeType
        override val from = pair.assetIn.fullId
        override val to = pair.assetOut.fullId
        override val isTerminal = true

        override suspend fun beginOperation(args: AtomicSwapOperationArgs): AtomicSwapOperation = DepositOperation(args)

        private inner class DepositOperation(private val args: AtomicSwapOperationArgs) : AtomicSwapOperation {

            override val assetIn = from

            override val assetOut = to

            override val estimatedSwapLimit = args.estimatedSwapLimit

            @Throws(SocketTimeoutException::class, EvmRpcException::class)
            override suspend fun estimateFee(isServiceCommissionOperation: Boolean) = depositFees.estimateFee(pair.assetIn, args)

            override suspend fun additionalMaxAmountDeduction() = depositFees.minimumBalance(pair.assetIn)

            override suspend fun requiredAmountInToGetAmountOut(extraOutAmount: Balance) = quote(extraOutAmount, SwapDirection.SPECIFIED_OUT)

            // Quotes and fees use the graph. Only ExternalSwapOrderInteractor can submit a confirmed deposit.
            override suspend fun submit(args: AtomicSwapOperationSubmissionArgs): Result<SwapSubmissionResult> =
                Result.failure(UnsupportedOperationException("Deposit submission requires a confirmed order"))

            override suspend fun execute(args: AtomicSwapOperationSubmissionArgs): Result<SwapExecutionCorrection> =
                Result.failure(UnsupportedOperationException("Deposit execution requires a confirmed order"))

            override suspend fun constructDisplayData(netFlow: SegmentNetFlow) = AtomicOperationDisplayData.Exchange(
                from = assetIn.withAmount(netFlow.amountIn),
                to = assetOut.withAmount(netFlow.amountOut),
                providerName = DISPLAY_NAME,
            )
        }

        override suspend fun debugLabel() = "Exchanger A"

        override fun weightForAppendingTo(path: Path<WeightedEdge<FullChainAssetId>>) = QuotableEdge.DEFAULT_SEGMENT_WEIGHT

        override fun predecessorHandlesFees(predecessor: SwapGraphEdge) = false

        override suspend fun canTransferOutWholeAccountBalance() = true

        override suspend fun canPayNonNativeFeesInIntermediatePosition() = true

        private fun intermediateAmount(amount: Balance, direction: SwapDirection): Balance {
            val asset = if (direction == SwapDirection.SPECIFIED_IN) pair.assetIn else pair.assetOut
            val unit = Balance.TEN.pow(asset.precision.value - constraints.forAsset(asset).maxFractionDigits)
            val remainder = amount.mod(unit)
            if (remainder == Balance.ZERO) return amount
            return if (direction == SwapDirection.SPECIFIED_IN) amount - remainder else amount + unit - remainder
        }

        override suspend fun quote(amount: Balance, direction: SwapDirection): Balance = quoteAmounts(amount, direction).counterpart

        override suspend fun quoteAmounts(amount: Balance, direction: SwapDirection, isIntermediate: Boolean): QuotedAmounts {
            when (restriction.value) {
                SwapRestrictionKind.REGION -> throw SwapRegionUnavailableException()
                SwapRestrictionKind.NONE -> Unit
            }
            val requestAmount = if (isIntermediate) intermediateAmount(amount, direction) else amount
            val result = try {
                request { quotes.quote(ExchangerAQuoteArgs(pair = pair, amount = requestAmount, swapDirection = direction)) }
            } catch (refused: SwapRegionUnavailableException) {
                restriction.value = SwapRestrictionKind.REGION
                throw refused
            }
            return when (result) {
                is ExchangerAQuoteResult.OutOfRange -> throw when (result.reason) {
                    ExchangerAQuoteResult.OutOfRange.Reason.BELOW_MINIMUM -> QuoteProviderException.DepositLimit.BelowMinimum(pair.assetIn, result.limits.min)
                    ExchangerAQuoteResult.OutOfRange.Reason.ABOVE_MAXIMUM -> QuoteProviderException.DepositLimit.AboveMaximum(pair.assetIn, result.limits.max)
                }
                is ExchangerAQuoteResult.Quote -> when (direction) {
                    SwapDirection.SPECIFIED_IN -> QuotedAmounts(
                        specified = result.amountIn.amount,
                        counterpart = result.amountOut.amount,
                        executionTime = result.executionTime,
                        simulation = result.simulation,
                        providerWarning = result.warning,
                    )
                    SwapDirection.SPECIFIED_OUT -> QuotedAmounts(
                        specified = result.amountOut.amount,
                        counterpart = result.amountIn.amount,
                        executionTime = result.executionTime,
                        simulation = result.simulation,
                        providerWarning = result.warning,
                    )
                }
            }
        }
    }
}
