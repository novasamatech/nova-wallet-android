package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerAGraphEdge
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.FeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_api.domain.model.WithDebugLabel
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_api.domain.model.toExecuteArgs
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDustCheckFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapExecutionTimeRangePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeComponentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeSegmentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapGasPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.mapFromModel
import io.novafoundation.nova.feature_swap_api.presentation.model.toParcel
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

class SwapOperationPayloadMapper @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val swapService: SwapService,
) {

    fun toPayload(state: SwapState, metaAccountId: Long, returnToTab: Boolean): SwapOperationPayload {
        val quote = state.quote
        val estimate = quote.executionEstimate
        return SwapOperationPayload(
            metaAccountId = metaAccountId,
            quote = SwapQuotePayload(
                assetIn = quote.assetIn.toAssetPayload(),
                assetOut = quote.assetOut.toAssetPayload(),
                amountIn = quote.planksIn,
                amountOut = quote.planksOut,
                requestedAmount = quote.requestedAmount,
                priceImpact = quote.priceImpact.inFraction,
                direction = quote.direction.toParcel(),
                route = quote.quotedPath.path.map {
                    SwapRouteEdgePayload(
                        assetIn = it.edge.from.toAssetPayload(),
                        assetOut = it.edge.to.toAssetPayload(),
                        exchange = it.edge.toExchangePayload(),
                        pool = it.edge.poolId?.identifier,
                        quotedAmount = it.quotedAmount,
                        quote = it.quote,
                        simulation = it.simulation,
                        providerWarning = it.providerWarning,
                        executionTime = it.executionTime?.let { time ->
                            SwapExecutionTimeRangePayload(time.start.inWholeMilliseconds, time.endInclusive.inWholeMilliseconds)
                        }
                    )
                },
                roughFeeIn = quote.quotedPath.roughFeeEstimation.inAssetIn,
                roughFeeOut = quote.quotedPath.roughFeeEstimation.inAssetOut,
                executionMillis = estimate?.atomicOperationsEstimates?.map { it.inWholeMilliseconds },
                executionBufferMillis = estimate?.additionalBuffer?.inWholeMilliseconds ?: 0L,
                depositMillis = (estimate as? SwapExecutionEstimate.External)?.depositTime?.inWholeMilliseconds
            ),
            slippage = state.slippage.inFraction,
            fee = state.fee.toPayload(),
            returnToTab = returnToTab,
            dustCheckFee = state.dustCheckFee.toPayload()
        )
    }

    suspend fun fromPayload(payload: SwapOperationPayload, scope: CoroutineScope): SwapState {
        val snapshot = payload.quote
        val route = swapService.resolveRoute(snapshot.routeIds(), scope)
        val direction = snapshot.direction.mapFromModel()
        val quotedEdges = route.zip(snapshot.route) { edge, saved ->
            require(edge.toExchangePayload() == saved.exchange) {
                "Reviewed exchange asset IDs changed"
            }
            val time = saved.executionTime?.let { it.minMillis.milliseconds..it.maxMillis.milliseconds }
            QuotedEdge(
                quotedAmount = saved.quotedAmount,
                quote = saved.quote,
                edge = edge,
                executionTime = time,
                simulation = saved.simulation,
                providerWarning = saved.providerWarning,
            )
        }
        val quote = SwapQuote(
            amountIn = chainRegistry.asset(snapshot.assetIn.fullChainAssetId).withAmount(snapshot.amountIn),
            amountOut = chainRegistry.asset(snapshot.assetOut.fullChainAssetId).withAmount(snapshot.amountOut),
            requestedAmount = snapshot.requestedAmount,
            priceImpact = snapshot.priceImpact.fractions,
            quotedPath = QuotedPath(
                direction = direction,
                path = quotedEdges,
                netAmountOut = snapshot.amountOut,
                requestedAmount = snapshot.requestedAmount,
                roughFeeEstimation = PathRoughFeeEstimation(snapshot.roughFeeOut, snapshot.roughFeeIn)
            ),
            executionEstimate = snapshot.executionEstimate(),
            direction = direction
        )
        val feeAsset = chainRegistry.asset(payload.fee.segments.first().submissionFee.asset.fullChainAssetId)
        val operations = swapService.constructOperations(
            quote.toExecuteArgs(payload.slippage.fractions, feeAsset.toFeePaymentCurrency(), payload.metaAccountId)
        )
        require(operations.size == payload.fee.segments.size) { "Reviewed swap route changed" }
        val segments = operations.zip(payload.fee.segments) { operation, saved ->
            require(operation.assetIn == saved.assetIn.fullChainAssetId && operation.assetOut == saved.assetOut.fullChainAssetId)
            SwapFee.SwapSegment(
                operation = operation,
                fee = saved.restoreFee(),
                netFlow = SwapFee.SwapSegment.SegmentNetFlow(saved.amountIn, saved.amountOut, saved.amountOutMin)
            )
        }
        if (route.lastOrNull()?.exchangeType == SwapExchangeType.EXCHANGER_A) {
            val deposit = segments.last()
            val pay = chainRegistry.asset(deposit.operation.assetIn)
            require(pay.usesEvmTransfers() == (deposit.fee.submissionFee.fee is EvmFee)) { "Reviewed deposit fee type changed" }
        }
        val fee = SwapFee(
            segments = segments,
            intermediateSegmentFeesInAssetIn = payload.fee.intermediateFees.restore(),
            additionalMaxAmountDeduction = SwapMaxAdditionalAmountDeduction(payload.fee.maxAdditionalDeduction),
            route = route.map { it.routeId() }
        )
        return SwapState(quote, fee, payload.slippage.fractions, payload.dustCheckFee.toDomain())
    }

    private fun SwapGraphEdge.toExchangePayload(): SwapRouteEdgePayload.Exchange = when (this) {
        is ExchangerAGraphEdge -> SwapRouteEdgePayload.Exchange.ExchangerA(payAssetId = pair.remoteAssetInId, receiveAssetId = pair.remoteAssetOutId)
        else -> SwapRouteEdgePayload.Exchange.OnChain(exchangeType)
    }

    private fun SwapDustCheckFee.toPayload(): SwapDustCheckFeePayload = when (this) {
        SwapDustCheckFee.QuoteFee -> SwapDustCheckFeePayload.QuoteFee
        is SwapDustCheckFee.MaxFeeWithMargin -> SwapDustCheckFeePayload.MaxFeeWithMargin(amount)
    }

    private fun SwapDustCheckFeePayload.toDomain(): SwapDustCheckFee = when (this) {
        SwapDustCheckFeePayload.QuoteFee -> SwapDustCheckFee.QuoteFee
        is SwapDustCheckFeePayload.MaxFeeWithMargin -> SwapDustCheckFee.MaxFeeWithMargin(amount)
    }

    private fun SwapFee.toPayload() = SwapFeePayload(
        segments = segments.map { segment ->
            val fee = segment.fee
            SwapFeeSegmentPayload(
                assetIn = segment.operation.assetIn.toAssetPayload(),
                assetOut = segment.operation.assetOut.toAssetPayload(),
                submissionFee = fee.submissionFee.toPayload(),
                paidByAccount = fee.postSubmissionFees.paidByAccount.map { it.toPayload() },
                paidFromAmount = fee.postSubmissionFees.paidFromAmount.map { it.toPayload() },
                serviceCommission = fee.serviceCommission?.toPayload(),
                displayComponents = fee.constructDisplayData().components.map { component ->
                    SwapFeeComponentPayload(
                        crossChain = component.type == AtomicOperationFeeDisplayData.SwapFeeType.CROSS_CHAIN,
                        fees = component.fees.map { it.toPayload() }
                    )
                },
                amountIn = segment.netFlow.amountIn,
                amountOut = segment.netFlow.amountOut,
                amountOutMin = segment.netFlow.amountOutMin
            )
        },
        intermediateFees = intermediateSegmentFeesInAssetIn.toPayload(),
        maxAdditionalDeduction = additionalMaxAmountDeduction.fromCountedTowardsEd
    )

    private fun FeeBase.toPayload(): SwapFeeAmountPayload {
        val unwrapped = if (this is SubmissionFeeWithLabel) fee else this
        val origin = (unwrapped as? SubmissionFee)?.submissionOrigin
        return SwapFeeAmountPayload(
            asset = asset.toAssetPayload(),
            amount = amount,
            executingAccount = origin?.executingAccount?.copyOf(),
            signingAccount = origin?.signingAccount?.copyOf(),
            label = (this as? WithDebugLabel)?.debugLabel,
            gas = (unwrapped as? EvmFee)?.gasPayload(),
        )
    }

    private fun EvmFee.gasPayload(): SwapGasPayload {
        return when (val pricing = gasPricing) {
            is GasPricing.Legacy -> SwapGasPayload.Legacy(
                gasLimit = gasLimit,
                gasPrice = pricing.gasPrice,
                additionalFee = additionalFee,
                additionalFeeReserve = additionalFeeReserve
            )
            is GasPricing.Eip1559 -> SwapGasPayload.Eip1559(
                additionalFee = additionalFee,
                additionalFeeReserve = additionalFeeReserve,
                gasLimit = gasLimit,
                maxPriorityFeePerGas = pricing.maxPriorityFeePerGas,
                maxFeePerGas = pricing.maxFeePerGas,
                expectedFeePerGas = pricing.expectedFeePerGas,
            )
        }
    }

    private suspend fun SwapFeeAmountPayload.restore(): FeeBase = restoreFee(chainRegistry.asset(asset.fullChainAssetId))

    private suspend fun SwapFeeAmountPayload.restoreSubmissionFee(): SubmissionFeeWithLabel {
        return SubmissionFeeWithLabel(restore() as SubmissionFee, label ?: "Submission")
    }

    private suspend fun SwapFeeSegmentPayload.restoreFee(): AtomicSwapOperationFee {
        val submission = submissionFee.restoreSubmissionFee()
        val postSubmission = AtomicSwapOperationFee.PostSubmissionFees(
            paidByAccount = paidByAccount.map { it.restoreSubmissionFee() },
            paidFromAmount = paidFromAmount.map { FeeWithLabel(it.restore(), it.label.orEmpty()) }
        )
        val commission = serviceCommission?.restore()
        val display = AtomicOperationFeeDisplayData(
            displayComponents.map { component ->
                AtomicOperationFeeDisplayData.SwapFeeComponentDisplay(
                    fees = component.fees.map { it.restore() },
                    type = if (component.crossChain) {
                        AtomicOperationFeeDisplayData.SwapFeeType.CROSS_CHAIN
                    } else {
                        AtomicOperationFeeDisplayData.SwapFeeType.NETWORK
                    }
                )
            }
        )
        return RestoredOperationFee(submission, postSubmission, commission, display)
    }
}

internal fun SwapFeeAmountPayload.restoreFee(chainAsset: Chain.Asset): FeeBase {
    if (executingAccount == null && signingAccount == null && gas == null) return SubstrateFeeBase(amount = amount, asset = chainAsset)

    val origin = SubmissionOrigin(
        executingAccount = requireNotNull(executingAccount).copyOf(),
        signingAccount = requireNotNull(signingAccount).copyOf(),
    )
    val terms = gas ?: return SubstrateFee(amount = amount, submissionOrigin = origin, asset = chainAsset)
    val pricing = when (terms) {
        is SwapGasPayload.Legacy -> GasPricing.Legacy(terms.gasPrice)
        is SwapGasPayload.Eip1559 -> GasPricing.Eip1559(
            maxPriorityFeePerGas = terms.maxPriorityFeePerGas,
            maxFeePerGas = terms.maxFeePerGas,
            expectedFeePerGas = terms.expectedFeePerGas,
        )
    }
    val fee = EvmFee(
        gasLimit = terms.gasLimit,
        gasPricing = pricing,
        submissionOrigin = origin,
        asset = chainAsset,
        additionalFee = terms.additionalFee,
        additionalFeeReserve = terms.additionalFeeReserve
    )
    require(fee.amount == amount) { "Reviewed EVM gas reserve changed" }
    return fee
}

private class RestoredOperationFee(
    override val submissionFee: SubmissionFeeWithLabel,
    override val postSubmissionFees: AtomicSwapOperationFee.PostSubmissionFees,
    override val serviceCommission: FeeBase?,
    private val displayData: AtomicOperationFeeDisplayData,
) : AtomicSwapOperationFee {

    override fun constructDisplayData(): AtomicOperationFeeDisplayData = displayData
}

internal fun SwapQuotePayload.routeIds(): List<SwapRouteEdgeId> = route.map { edge ->
    SwapRouteEdgeId(
        from = edge.assetIn.fullChainAssetId,
        to = edge.assetOut.fullChainAssetId,
        exchangeType = edge.exchangeType,
        pool = edge.pool,
    )
}

internal fun SwapQuotePayload.executionEstimate(): SwapExecutionEstimate? = executionMillis?.let { durations ->
    val times = durations.map { it.milliseconds }
    val buffer = executionBufferMillis.milliseconds
    val terminal = route.lastOrNull()
    if (terminal?.exchangeType == SwapExchangeType.EXCHANGER_A) {
        SwapExecutionEstimate.External(
            atomicOperationsEstimates = times,
            additionalBuffer = buffer,
            depositTime = depositMillis?.milliseconds,
            providerTime = terminal.executionTime?.let { it.minMillis.milliseconds..it.maxMillis.milliseconds }
        )
    } else {
        SwapExecutionEstimate.OnChain(atomicOperationsEstimates = times, additionalBuffer = buffer)
    }
}
