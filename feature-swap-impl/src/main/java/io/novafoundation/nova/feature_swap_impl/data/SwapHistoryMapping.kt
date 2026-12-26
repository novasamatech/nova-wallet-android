package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId

@Throws(IllegalStateException::class)
fun mapSwapHistoryRecordFromLocal(
    saved: SwapWithDetails,
    orderAttemptsByStep: Map<String, List<SwapHistoryStep.ExchangerA.OrderAttempt>>,
    chains: Map<ChainId, Chain>,
): SwapHistoryRecord {
    val steps = saved.steps.sortedBy { it.position }.map { step ->
        val route = step.route.map { mapSwapHistoryRouteEdgeFromLocal(it, chains) }
        val orders = orderAttemptsByStep[step.id].orEmpty()
        // Execution limits are gross. Only the confirmed net flow represents the estimate shown to the user.
        val amountIn = step.route.first().estimatedAmountInPlanks?.toBigInteger()
        val amountOut = step.route.last().estimatedAmountOutPlanks?.toBigInteger()
        val order = orders.maxByOrNull { it.attemptIndex }?.state as? ExternalSwapHistoryState.Created
        val signedHash = step.execution?.signedHash ?: order?.execution?.signedHash
        val networkFees = mapSwapHistoryNetworkFees(step, saved.swap.confirmedFees, signedHash)
        when (step.type) {
            SwapStepLocal.Type.EXCHANGER_A -> {
                check(route.size == 1 && step.execution == null) { "An external order must have its own execution step" }
                SwapHistoryStep.ExchangerA(
                    route = route,
                    attempts = orders.sortedBy { it.attemptIndex },
                    simulation = step.route.single().simulationScenario ?: ChangeNowSimulation.DISABLED,
                    estimatedAmountInPlanks = amountIn,
                    estimatedAmountOutPlanks = amountOut,
                    networkFees = networkFees,
                )
            }
            SwapStepLocal.Type.ON_CHAIN -> {
                check(orders.isEmpty()) { "An on-chain step cannot contain external orders" }
                SwapHistoryStep.OnChain(
                    route = route,
                    execution = step.execution?.let(::mapSwapStepExecutionFromLocal),
                    estimatedAmountInPlanks = amountIn,
                    estimatedAmountOutPlanks = amountOut,
                    networkFees = networkFees,
                )
            }
        }
    }
    return SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = saved.swap.metaId, swapId = saved.swap.id),
        amountIn = saved.swap.amountIn.toBigDecimal(),
        estimatedAmountOut = saved.swap.estimatedAmountOut.toBigDecimal(),
        requestedAmount = saved.swap.requestedAmount.toBigDecimal(),
        direction = if (saved.swap.specifiedIn) SwapDirection.SPECIFIED_IN else SwapDirection.SPECIFIED_OUT,
        createdAt = saved.swap.createdAt,
        slippage = saved.swap.slippage,
        submissionFees = saved.swap.confirmedFees.filter { it.kind == SwapFeeLocal.Kind.SUBMISSION }
            .associate { it.segmentIndex to mapSwapRouteAssetToCreateParams(it.asset).withAmount(it.amountInPlanks.toBigInteger()) },
        steps = steps,
    )
}

@Throws(IllegalStateException::class)
fun mapSwapStepsToLocal(params: CreateSwapHistoryEntryParams): List<SwapStepLocal> {
    return params.steps.sortedBy { it.position }.groupBy { it.segmentIndex }.map { (segmentIndex, edges) ->
        val route = edges.map { edge ->
            SwapRouteEdgeLocal(
                exchangeType = mapSwapExchangeTypeToLocal(edge.exchangeType),
                assetIn = mapSwapRouteAssetToLocal(edge.assetIn),
                assetOut = mapSwapRouteAssetToLocal(edge.assetOut),
                poolId = edge.poolId,
                simulationScenario = edge.simulation.takeUnless { it == ChangeNowSimulation.DISABLED },
                estimatedAmountInPlanks = edge.estimatedAmountInPlanks?.toString(),
                estimatedAmountOutPlanks = edge.estimatedAmountOutPlanks?.toString(),
            )
        }
        val type = if (route.any { it.exchangeType == SwapExchangeTypeLocal.EXCHANGER_A }) {
            check(route.size == 1) { "An external order must have its own execution step" }
            SwapStepLocal.Type.EXCHANGER_A
        } else {
            SwapStepLocal.Type.ON_CHAIN
        }
        SwapStepLocal(swapId = params.id, id = edges.first().id, position = segmentIndex, type = type, route = route)
    }
}

@Throws(IllegalStateException::class)
fun mapSwapStepsToCreateParams(steps: List<SwapStepLocal>): List<CreateSwapHistoryEntryParams.Step> {
    var position = 0
    return steps.sortedBy { it.position }.flatMap { step ->
        step.route.map { edge ->
            val edgePosition = position++
            CreateSwapHistoryEntryParams.Step(
                id = edgePosition.toString(),
                exchangeType = mapSwapExchangeTypeFromLocal(edge.exchangeType),
                assetIn = mapSwapRouteAssetToCreateParams(edge.assetIn),
                assetOut = mapSwapRouteAssetToCreateParams(edge.assetOut),
                poolId = edge.poolId,
                segmentIndex = step.position,
                position = edgePosition,
                simulation = edge.simulationScenario ?: ChangeNowSimulation.DISABLED,
                estimatedAmountInPlanks = edge.estimatedAmountInPlanks?.toBigInteger(),
                estimatedAmountOutPlanks = edge.estimatedAmountOutPlanks?.toBigInteger(),
            )
        }
    }
}

private fun List<SwapFeeLocal>.filterNetworkFees(segmentIndex: Int): List<SwapFeeLocal> =
    filter { it.segmentIndex == segmentIndex && it.kind != SwapFeeLocal.Kind.SERVICE_COMMISSION }

private fun mapSwapHistoryNetworkFees(
    step: SwapStepLocal,
    confirmedFees: List<SwapFeeLocal>,
    signedHash: String?,
): List<SwapHistoryStep.NetworkFee> {
    val saved = confirmedFees.filterNetworkFees(step.position)
    val executionFees = step.execution?.confirmedFees.orEmpty().filterNetworkFees(step.position)
    val fees = executionFees.ifEmpty { saved }.map { fee ->
        val payment = saved.singleOrNull { it.kind == fee.kind && it.asset == fee.asset }?.payment
        fee.copy(payment = payment?.takeIf { it.transactionHash == signedHash })
    }

    // Match confirmation: submission first, then execution before delivery within the cross-chain component.
    val orderedKinds = listOf(SwapFeeLocal.Kind.SUBMISSION, SwapFeeLocal.Kind.PAID_FROM_AMOUNT, SwapFeeLocal.Kind.PAID_BY_ACCOUNT)
    return orderedKinds.flatMap { kind -> fees.filter { it.kind == kind } }
        .groupBy { if (it.kind == SwapFeeLocal.Kind.SUBMISSION) SwapFeeType.NETWORK else SwapFeeType.CROSS_CHAIN }
        .flatMap { (type, componentFees) ->
            componentFees.groupBy { it.asset }.map { (asset, assetFees) ->
                val amount = assetFees.sumOf { fee ->
                    (fee.payment?.amountInPlanks ?: fee.displayAmountInPlanks ?: fee.amountInPlanks).toBigInteger()
                }
                SwapHistoryStep.NetworkFee(
                    type = type,
                    amount = mapSwapRouteAssetToCreateParams(asset).withAmount(amount),
                    isEstimated = assetFees.any { it.payment == null },
                )
            }
        }
}

private fun mapSwapRouteAssetToLocal(asset: FullChainAssetId) = AssetAndChainId(chainId = asset.chainId, assetId = asset.assetId)

private fun mapSwapRouteAssetToCreateParams(asset: AssetAndChainId) = FullChainAssetId(chainId = asset.chainId, assetId = asset.assetId)

private fun mapSwapHistoryRouteEdgeFromLocal(edge: SwapRouteEdgeLocal, chains: Map<ChainId, Chain>) = SwapHistoryStep.RouteEdge(
    exchangeType = mapSwapExchangeTypeFromLocal(edge.exchangeType),
    assetIn = mapSwapHistoryAssetFromLocal(edge.assetIn, chains),
    assetOut = mapSwapHistoryAssetFromLocal(edge.assetOut, chains),
    poolId = edge.poolId,
)

private fun mapSwapHistoryAssetFromLocal(asset: AssetAndChainId, chains: Map<ChainId, Chain>) = SwapHistoryStep.Asset(
    id = FullChainAssetId(chainId = asset.chainId, assetId = asset.assetId),
    chainAsset = chains[asset.chainId]?.assetsById?.get(asset.assetId),
)
