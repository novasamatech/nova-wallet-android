package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import javax.inject.Inject

internal class SwapExecutionPlanFormatter @Inject constructor(
    operationPayload: SwapOperationPayload,
    private val chainRegistry: ChainRegistry,
    private val resourceManager: ResourceManager,
    private val stagesFormatter: SwapStagesFormatter,
) {

    // A batch can contain multiple route edges, but executes as a single fee segment.
    private val segments = operationPayload.fee.segments

    private val hasProvider = operationPayload.quote.route.lastOrNull()?.exchangeType == SwapExchangeType.EXCHANGER_A

    fun preparing(): List<SwapStageModel> {
        if (hasProvider && segments.size == 1) return stagesFormatter.beforeDeposit()

        return operations { SwapStageStatus.UPCOMING }
    }

    fun inProgress(stepIndex: Int): List<SwapStageModel> = operations { index ->
        when {
            index < stepIndex -> SwapStageStatus.COMPLETED
            index == stepIndex -> SwapStageStatus.ACTIVE
            else -> SwapStageStatus.UPCOMING
        }
    }

    fun completed(): List<SwapStageModel> = operations { SwapStageStatus.COMPLETED }

    fun deposit(status: SwapStageStatus): List<SwapStageModel> {
        if (segments.size == 1) return stagesFormatter.beforeDeposit(status)

        return operations { index -> if (index == segments.lastIndex) status else SwapStageStatus.COMPLETED }
    }

    fun remaining(state: SwapExecutionProgress.Remaining, chains: Map<ChainId, Chain>): List<SwapStageModel> {
        val record = state.route.record
        val pending = record.steps.drop(record.completedOnChainSteps.size)
        if (pending.singleOrNull() is SwapHistoryStep.ExchangerA) {
            val creationUnknown = state.reason == SwapExecutionProgress.Remaining.Reason.CREATION_UNKNOWN
            return stagesFormatter.beforeDeposit(if (creationUnknown) SwapStageStatus.UNKNOWN else SwapStageStatus.UPCOMING)
        }

        return pending.map { step ->
            operation(
                assetIn = step.assetIn.id,
                assetOut = step.assetOut.id,
                isProvider = step is SwapHistoryStep.ExchangerA,
                status = SwapStageStatus.UPCOMING,
                chains = chains,
            )
        }
    }

    private fun operations(status: (Int) -> SwapStageStatus): List<SwapStageModel> {
        val chains = chainRegistry.chainsById.replayCache.lastOrNull().orEmpty()
        return segments.mapIndexed { index, segment ->
            operation(
                assetIn = segment.assetIn.fullChainAssetId,
                assetOut = segment.assetOut.fullChainAssetId,
                isProvider = hasProvider && index == segments.lastIndex,
                status = status(index),
                chains = chains,
            )
        }
    }

    private fun operation(
        assetIn: FullChainAssetId,
        assetOut: FullChainAssetId,
        isProvider: Boolean,
        status: SwapStageStatus,
        chains: Map<ChainId, Chain>,
    ): SwapStageModel {
        val source = chains[assetIn.chainId]
        val destination = chains[assetOut.chainId]
        val from = source?.assetsById?.get(assetIn.assetId)?.symbol?.value
        val to = destination?.assetsById?.get(assetOut.assetId)?.symbol?.value
        val pair = when {
            from == null || to == null -> null
            from == to -> from
            else -> resourceManager.getString(R.string.swap_history_pair, from, to)
        }
        val crossChain = assetIn.chainId != assetOut.chainId
        val title = when {
            isProvider -> ExchangerAAssetExchange.DISPLAY_NAME
            !crossChain -> pair ?: resourceManager.getString(R.string.swap_route_segment_swap_title)
            source != null && destination != null -> resourceManager.getString(R.string.swap_history_pair, source.name, destination.name)
            else -> resourceManager.getString(R.string.swap_route_segment_transfer_title)
        }

        return SwapStageModel(
            title = title,
            status = status,
            subtitle = if (isProvider || crossChain) pair else source?.name,
        )
    }
}
