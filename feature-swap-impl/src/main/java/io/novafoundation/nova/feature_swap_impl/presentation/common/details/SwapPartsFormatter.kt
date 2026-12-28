package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.route
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.ExternalSwapDetails
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.math.BigDecimal
import javax.inject.Inject

internal class SwapPartsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val tokenFormatter: TokenFormatter,
) {

    fun format(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        external: ExternalSwapDetails?,
        now: Long,
        endExclusive: Int = record.steps.size,
    ): List<SwapPartModel> {
        val ranges = mutableListOf<IntRange>()
        var first = 0
        while (first < endExclusive) {
            val step = record.steps[first]
            var last = first
            if (step is SwapHistoryStep.OnChain && step.status == Status.COMPLETED) {
                while (last + 1 < endExclusive) {
                    val next = record.steps[last + 1]
                    if (next !is SwapHistoryStep.OnChain || next.status != Status.COMPLETED) break
                    last++
                }
            }
            ranges += first..last
            first = last + 1
        }
        return ranges.mapIndexed { index, range ->
            val steps = record.steps.slice(range)
            val last = steps.last()
            val exchange = last is SwapHistoryStep.ExchangerA
            val destination = chains[last.assetOut.id.chainId]?.name
            val name = when {
                exchange -> ExchangerAAssetExchange.DISPLAY_NAME
                last.status == Status.COMPLETED && destination != null -> resourceManager.getString(R.string.swap_operations_on_network, destination)
                else -> networks(steps, chains)
            }
            val title = if (ranges.size > 1 || endExclusive < record.steps.size) {
                resourceManager.getString(R.string.swap_part_title, index + 1, name)
            } else {
                name
            }
            val unknownResult = (last as? SwapHistoryStep.OnChain)?.execution?.hasUnknownResult(now) == true
            val status = if (unknownResult) SwapStageStatus.UNKNOWN else last.status.stageStatus()
            val timestamp = when (last) {
                is SwapHistoryStep.OnChain -> last.execution?.createdAt
                is SwapHistoryStep.ExchangerA -> record.externalExecution?.updatedAt?.time
            }
            val showStages = exchange && status != SwapStageStatus.COMPLETED && status != SwapStageStatus.REFUNDED
            SwapPartModel(
                header = SwapStageModel(title = title, status = status, subtitle = summary(record, range, chains)),
                time = timestamp?.takeIf { status == SwapStageStatus.COMPLETED || status == SwapStageStatus.REFUNDED }?.let(resourceManager::formatTime),
                route = steps.route().toRouteModel(chains),
                breakdown = SwapBreakdownPayload.History(swapId = record.id.swapId, firstStep = range.first, lastStep = range.last),
                stages = if (showStages) external?.stages.orEmpty() else emptyList(),
                rows = if (exchange) external?.rows.orEmpty() else transactions(steps, chains, now),
            )
        }
    }

    private fun networks(steps: List<SwapHistoryStep>, chains: Map<ChainId, Chain>): String {
        val names = steps.flatMap { step ->
            step.route.flatMap { listOf(it.assetIn.id.chainId, it.assetOut.id.chainId) }
        }.distinct().mapNotNull { chains[it]?.name }

        return when (names.size) {
            0 -> resourceManager.getString(R.string.operations_swap_title)
            2 -> resourceManager.getString(R.string.swap_operations_on_two_networks, names.first(), names.last())
            else -> resourceManager.getString(R.string.swap_operations_on_network, names.joinToString())
        }
    }

    private fun summary(record: SwapHistoryRecord, range: IntRange, chains: Map<ChainId, Chain>): String? {
        val first = record.steps[range.first]
        val last = record.steps[range.last]
        if (last.status == Status.NOT_STARTED) return resourceManager.getString(R.string.swap_history_not_started)
        if (last.status == Status.UNKNOWN) return resourceManager.getString(R.string.swap_execution_unknown_title)
        val pay = record.stepPay(range.first) as? SwapHistoryPay.Known ?: return null
        val input = first.assetIn.chainAsset ?: return null
        val spent = amount(pay.amount, input, estimated = pay is SwapHistoryPay.Estimated)
        val received = record.stepReceive(range.last)
        if (received is SwapHistoryReceive.Refunded) {
            val refundAsset = last.assetIn.chainAsset ?: return null
            val label = resourceManager.getString(R.string.swap_external_refunded)
            return resourceManager.getString(R.string.swap_operations_summary, label, amount(received.amount, refundAsset, estimated = false))
        }
        val output = last.assetOut.chainAsset ?: return spent
        val value = when (received) {
            is SwapHistoryReceive.Estimated -> amount(received.amount, output, estimated = true)
            is SwapHistoryReceive.Received -> amount(received.amount, output, estimated = false)
            SwapHistoryReceive.Unknown, is SwapHistoryReceive.Refunded -> return spent
        }
        val pair = resourceManager.getString(R.string.swap_history_pair, spent, value)
        val destination = chains[last.assetOut.id.chainId]?.name ?: return pair
        return resourceManager.getString(R.string.swap_completed_pair, pair, destination)
    }

    private fun amount(value: BigDecimal, asset: Chain.Asset, estimated: Boolean): String {
        val token = tokenFormatter.formatToken(value, asset.symbol, TokenConfig(useAbbreviation = false))
        return if (estimated) resourceManager.getString(R.string.swap_history_estimated_amount, token) else token.toString()
    }

    private fun Status.stageStatus(): SwapStageStatus = when (this) {
        Status.COMPLETED -> SwapStageStatus.COMPLETED
        Status.PENDING -> SwapStageStatus.ACTIVE
        Status.NOT_STARTED -> SwapStageStatus.UPCOMING
        Status.FAILED, Status.EXPIRED -> SwapStageStatus.FAILED
        Status.REFUNDED -> SwapStageStatus.REFUNDED
        Status.ON_HOLD -> SwapStageStatus.ON_HOLD
        Status.UNKNOWN, Status.PARTIALLY_COMPLETED -> SwapStageStatus.UNKNOWN
    }

    private fun transactions(
        steps: List<SwapHistoryStep>,
        chains: Map<ChainId, Chain>,
        now: Long,
    ): List<Row> = buildList {
        steps.filterIsInstance<SwapHistoryStep.OnChain>().forEach { step ->
            val execution = step.execution ?: return@forEach
            val hash = execution.signedHash ?: return@forEach
            val chain = chains[execution.chainId]
            val action = if (chain == null) {
                Action.Info(title = R.string.common_transaction_id, value = hash)
            } else {
                Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
            }
            val transfer = step.route.first().exchangeType == SwapExchangeType.CROSS_CHAIN
            val title = if (transfer) R.string.swap_route_segment_transfer_title else R.string.swap_route_segment_swap_title
            add(
                Row(
                    title = title,
                    value = hash.ellipsizeMiddle(4),
                    secondary = stateLabel(execution, now),
                    action = action,
                )
            )
        }
    }

    private fun stateLabel(execution: SwapStepExecution, now: Long): String? {
        val label = when (execution.state) {
            SwapStepExecution.State.Signing -> R.string.swap_history_signing
            SwapStepExecution.State.NotSubmitted -> R.string.swap_history_not_submitted
            SwapStepExecution.State.SubmissionUnknown -> R.string.swap_execution_unknown_title
            SwapStepExecution.State.AwaitingExecution -> {
                val unknownResult = execution.hasUnknownResult(now)
                if (unknownResult) R.string.swap_history_result_unknown else R.string.swap_history_awaiting_execution
            }
            SwapStepExecution.State.OriginExecuted -> R.string.swap_history_origin_executed
            SwapStepExecution.State.Failed -> R.string.common_failed
            SwapStepExecution.State.DeliveryFailed -> R.string.swap_history_delivery_failed
            is SwapStepExecution.State.Completed -> return null
        }
        return resourceManager.getString(label)
    }
}
