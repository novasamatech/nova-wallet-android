package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import javax.inject.Inject

internal class SwapCompletedOperationsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val tokenFormatter: TokenFormatter,
) {

    fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>, resumable: Boolean = false): SwapCompletedOperationsModel? {
        if (record.steps.lastOrNull() !is SwapHistoryStep.ExchangerA) return null
        val completed = record.completedOnChainSteps
        if (completed.isEmpty()) return null

        val networks = completed.flatMap { step ->
            step.route.flatMap { edge -> listOf(edge.assetIn.id.chainId, edge.assetOut.id.chainId) }
        }.distinct().map { chains[it]?.name ?: it }
        val title = if (networks.size == 2) {
            resourceManager.getString(R.string.swap_operations_on_two_networks, networks.first(), networks.last())
        } else {
            resourceManager.getString(R.string.swap_operations_on_network, networks.joinToString())
        }

        val destination = chains[completed.last().assetOut.id.chainId]?.name
        return SwapCompletedOperationsModel(
            title = if (resumable) resourceManager.getString(R.string.swap_part_title, 1, title) else title,
            summary = summary(record.pay, completed, destination.takeIf { resumable }),
            time = if (resumable) completed.last().execution?.createdAt?.let(resourceManager::formatTime) else null,
            operations = completed.map { operation(it, chains) },
        )
    }

    private fun summary(pay: SwapHistoryPay.Known, steps: List<SwapHistoryStep.OnChain>, destination: String?): String {
        val count = resourceManager.getQuantityString(R.plurals.swap_execution_operations_completed, steps.size, steps.size)
        val input = steps.first().assetIn.chainAsset ?: return count
        val received = receivedAmount(steps.last()) ?: return count
        val amount = tokenFormatter.formatToken(pay.amount, input.symbol, TokenConfig(useAbbreviation = false))
        val spent = if (pay is SwapHistoryPay.Estimated) resourceManager.getString(R.string.swap_history_estimated_amount, amount) else amount
        val pair = resourceManager.getString(R.string.swap_history_pair, spent, received)
        if (destination != null) return resourceManager.getString(R.string.swap_completed_pair, pair, destination)

        return resourceManager.getString(R.string.swap_operations_summary, pair, count)
    }

    private fun operation(step: SwapHistoryStep.OnChain, chains: Map<ChainId, Chain>): SwapStageModel {
        val source = step.assetIn.id.chainId
        val destination = step.assetOut.id.chainId
        val network = chains[destination]?.name ?: destination
        val from = step.assetIn.chainAsset?.symbol
        val to = step.assetOut.chainAsset?.symbol
        val title = when {
            source != destination -> resourceManager.getString(R.string.swap_history_pair, chains[source]?.name ?: source, network)
            from != null && to != null -> resourceManager.getString(R.string.swap_history_pair, from.value, to.value)
            else -> network
        }

        return SwapStageModel(
            title = title,
            status = SwapStageStatus.COMPLETED,
            subtitle = receivedAmount(step)?.let { resourceManager.getString(R.string.swap_remaining_credit, it, network) },
        )
    }

    private fun receivedAmount(step: SwapHistoryStep.OnChain): CharSequence? {
        val asset = step.assetOut.chainAsset ?: return null
        val amount = step.receivedAmount ?: return null
        return tokenFormatter.formatToken(amount, asset.symbol, TokenConfig(useAbbreviation = false))
    }
}
