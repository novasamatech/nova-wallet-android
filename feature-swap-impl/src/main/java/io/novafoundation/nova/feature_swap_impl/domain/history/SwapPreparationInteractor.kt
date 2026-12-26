package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.model.decimalAmount
import javax.inject.Inject

class SwapPreparationInteractor @Inject constructor(
    private val historyRepository: SwapHistoryRepository,
) {

    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    suspend fun prepare(
        swapId: String,
        metaAccountId: Long,
        quote: SwapQuote,
        fee: SwapFee,
        slippage: Fraction,
    ) {
        val route = quote.quotedPath.path.map { it.edge.routeId() }
        require(route == fee.route && route.isNotEmpty()) { "The fee must belong to the confirmed route" }
        val savedSteps = historyRepository.steps(metaAccountId, swapId)
        var nextStep = 0
        val steps = buildList {
            fee.segments.forEachIndexed { segmentIndex, segment ->
                require(route[nextStep].from == segment.operation.assetIn)
                val firstPosition = nextStep
                do {
                    val position = nextStep++
                    val edge = route[position]
                    add(
                        CreateSwapHistoryEntryParams.Step(
                            id = position.toString(),
                            exchangeType = edge.exchangeType,
                            assetIn = edge.from,
                            assetOut = edge.to,
                            poolId = edge.pool,
                            segmentIndex = segmentIndex,
                            position = position,
                            simulation = quote.quotedPath.path[position].simulation,
                            estimatedAmountInPlanks = segment.netFlow.amountIn.takeIf { position == firstPosition },
                            estimatedAmountOutPlanks = segment.netFlow.amountOut.takeIf { edge.to == segment.operation.assetOut },
                        )
                    )
                } while (edge.to != segment.operation.assetOut && nextStep < route.size)
                require(last().assetOut == segment.operation.assetOut)
            }
        }
        require(nextStep == route.size)
        if (savedSteps.isNotEmpty()) {
            val savedRoute = savedSteps.map { it.withoutEstimates() }
            val reviewedRoute = steps.map { it.withoutEstimates() }
            require(savedRoute == reviewedRoute) { "The confirmed swap must preserve the saved route" }
        }
        val requestedAsset = when (quote.direction) {
            SwapDirection.SPECIFIED_IN -> quote.assetIn
            SwapDirection.SPECIFIED_OUT -> quote.assetOut
        }
        val fees = fee.segments.flatMapIndexed { segmentIndex, segment -> segment.fee.historyFees(segmentIndex) }
        val params = CreateSwapHistoryEntryParams(
            id = swapId,
            metaAccountId = metaAccountId,
            amountIn = quote.amountIn.decimalAmount,
            estimatedAmountOut = quote.assetOut.amountFromPlanks(fee.segments.last().netFlow.amountOut),
            requestedAmount = requestedAsset.amountFromPlanks(quote.requestedAmount),
            direction = quote.direction,
            slippage = slippage.inFraction,
            confirmedAt = System.currentTimeMillis(),
            steps = savedSteps.ifEmpty { steps },
            fees = fees,
        )
        historyRepository.save(params)
    }

    private fun CreateSwapHistoryEntryParams.Step.withoutEstimates() = copy(estimatedAmountInPlanks = null, estimatedAmountOutPlanks = null)
}
