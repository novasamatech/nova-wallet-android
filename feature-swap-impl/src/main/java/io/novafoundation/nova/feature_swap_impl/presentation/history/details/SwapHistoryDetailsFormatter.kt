package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsFormatter
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toPayload
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import javax.inject.Inject

internal class SwapHistoryDetailsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val tokenFormatter: TokenFormatter,
    private val historyFormatter: SwapHistoryFormatter,
    private val assetsFormatter: SwapRecordAssetsFormatter,
    private val completedOperationsFormatter: SwapCompletedOperationsFormatter,
    private val externalDetailsFormatter: ExternalSwapDetailsFormatter,
) {

    fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): SwapHistoryDetailsModel {
        val orderState = record.latestOrderAttempt?.state
        val external = record.externalExecution?.let { externalDetailsFormatter.format(it, chains) }
        val pay = historyFormatter.formatPay(record.pay, historyFormatter.symbol(record.assetIn, chains))
        val rows = buildList {
            addAll(summaryRows(record, chains, pay))
            record.createdAt?.let { add(Row(title = R.string.common_date, value = resourceManager.formatDateTime(it))) }
            record.steps.forEachIndexed { index, step -> addAll(stepRows(index, step, chains, external)) }
        }
        val orderMessage = when (orderState) {
            ExternalSwapHistoryState.CreationPending -> resourceManager.getString(R.string.swap_order_creation_unknown)
            ExternalSwapHistoryState.Creating, is ExternalSwapHistoryState.Created, null -> external?.message
        }
        val warning = if (record.isTrackingUnavailable) resourceManager.getString(R.string.swap_tracking_unavailable) else null
        val simulated = record.simulation != ChangeNowSimulation.DISABLED
        val simulationNotice = if (simulated) resourceManager.getString(R.string.swap_simulation_history_notice, record.simulation.name) else null
        return SwapHistoryDetailsModel(
            status = historyFormatter.status(record.status, simulated = simulated),
            message = listOfNotNull(simulationNotice, orderMessage).joinToString("\n\n").ifEmpty { null },
            warning = listOfNotNull(warning, external?.warning).joinToString("\n\n").ifEmpty { null },
            stages = external?.stages.orEmpty(),
            completedOperations = completedOperationsFormatter.format(record, chains),
            rows = rows,
            support = external?.support,
            amount = AmountModel(token = historyFormatter.formatAmount(record, chains), fiat = null),
            assets = assetsFormatter.format(record, chains),
            button = button(record),
        )
    }

    private fun button(record: SwapHistoryRecord): SwapHistoryDetailsModel.Button? {
        if (record.continuation is SwapContinuation.Available) return SwapHistoryDetailsModel.Button.Continue(record.id)
        val repeat = record.repeatParams() ?: return null
        val payload = repeat.toPayload(record.id.metaAccountId, record.slippage)
        return SwapHistoryDetailsModel.Button.Repeat(id = record.id, payload = payload)
    }

    private fun summaryRows(record: SwapHistoryRecord, chains: Map<ChainId, Chain>, pay: CharSequence): List<Row> {
        val payTitle = if (record.pay is SwapHistoryPay.Estimated) R.string.swap_history_estimated_pay else R.string.swap_history_paid
        val receive = record.receive
        val receiveAsset = if (receive is SwapHistoryReceive.Refunded) record.steps.last().assetIn.id else record.assetOut
        val receiveAmount = when (receive) {
            is SwapHistoryReceive.Received -> receive.amount
            is SwapHistoryReceive.Estimated -> receive.amount
            is SwapHistoryReceive.Refunded -> receive.amount
            SwapHistoryReceive.Unknown -> null
        }
        val receiveTitle = when (receive) {
            is SwapHistoryReceive.Estimated -> R.string.swap_history_estimated_receive
            is SwapHistoryReceive.Refunded -> R.string.swap_history_refund
            is SwapHistoryReceive.Received, SwapHistoryReceive.Unknown -> R.string.swap_history_received
        }
        return listOf(
            Row(title = payTitle, value = pay, secondary = chains[record.assetIn.chainId]?.name ?: record.assetIn.chainId),
            Row(
                title = receiveTitle,
                value = receiveAmount?.let { tokenFormatter.formatToken(it, historyFormatter.symbol(receiveAsset, chains)) } ?: "—",
                secondary = chains[receiveAsset.chainId]?.name ?: receiveAsset.chainId,
            ),
        )
    }

    private fun stepRows(
        index: Int,
        step: SwapHistoryStep,
        chains: Map<ChainId, Chain>,
        latestOrder: ExternalSwapDetails?,
    ): List<Row> = buildList {
        val routeStart = step.route.map { historyFormatter.symbol(it.assetIn.id, chains).value }.reduce { path, symbol ->
            resourceManager.getString(R.string.swap_history_pair, path, symbol)
        }
        val description = resourceManager.getString(
            R.string.swap_history_step,
            index + 1,
            routeStart,
            historyFormatter.symbol(step.assetOut.id, chains).value,
        )
        val status = when (step) {
            is SwapHistoryStep.OnChain -> stateLabel(step.execution?.state)
            is SwapHistoryStep.ExchangerA -> historyFormatter.status(step.status)
        }
        add(Row(title = R.string.swap_route, value = description, secondary = status))
        val networks = step.route.flatMap { listOf(it.assetIn.id.chainId, it.assetOut.id.chainId) }.distinct()
            .joinToString(" → ") { chains[it]?.name ?: it }
        add(Row(title = R.string.common_networks, value = networks))
        when (step) {
            is SwapHistoryStep.OnChain -> addAll(transactionRows(step, chains))
            is SwapHistoryStep.ExchangerA -> step.attempts.sortedBy { it.attemptIndex }.forEach { attempt ->
                addAll(orderAttemptRows(attempt, chains, latestOrder.takeIf { attempt == step.latestAttempt }))
            }
        }
    }

    private fun orderAttemptRows(
        attempt: SwapHistoryStep.ExchangerA.OrderAttempt,
        chains: Map<ChainId, Chain>,
        latestOrder: ExternalSwapDetails?,
    ): List<Row> = buildList {
        val state = attempt.state
        val details = when (state) {
            ExternalSwapHistoryState.Creating, ExternalSwapHistoryState.CreationPending -> null
            is ExternalSwapHistoryState.Created -> latestOrder ?: externalDetailsFormatter.format(state.execution, chains)
        }
        val status = when {
            details != null -> details.status
            state == ExternalSwapHistoryState.CreationPending -> resourceManager.getString(R.string.swap_order_creation_unknown)
            else -> historyFormatter.status(SwapHistoryRecord.Status.PENDING)
        }
        add(
            Row(
                title = R.string.swap_history_order_attempt,
                value = (attempt.attemptIndex + 1).toString(),
                secondary = status,
            )
        )
        details?.let { addAll(it.rows) }
    }

    private fun transactionRows(step: SwapHistoryStep.OnChain, chains: Map<ChainId, Chain>): List<Row> {
        val execution = step.execution ?: return emptyList()
        val hash = execution.signedHash ?: return emptyList()
        val chain = chains[execution.chainId]
        val action = if (chain == null) Action.Copy(hash) else Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
        val rows = mutableListOf(
            Row(title = R.string.transaction_details_hash_title, value = hash, secondary = stateLabel(execution.state), action = action)
        )
        execution.destinationBlockHash?.let { blockHash ->
            val chainId = execution.destinationChainId ?: step.assetOut.id.chainId
            rows += Row(
                title = R.string.swap_history_receiving_block,
                value = blockHash,
                secondary = chains[chainId]?.name ?: chainId,
                action = Action.Copy(blockHash),
            )
        }
        execution.actualSpentAmountInPlanks?.let { spent ->
            val inputAsset = step.assetIn.chainAsset
            if (inputAsset != null) {
                val amount = spent.toBigDecimal().movePointLeft(inputAsset.precision.value)
                rows += Row(
                    title = R.string.swap_history_paid,
                    value = tokenFormatter.formatToken(amount, inputAsset.symbol),
                    secondary = chains[inputAsset.chainId]?.name ?: inputAsset.chainId,
                )
            }
        }
        val received = step.receivedAmount
        val asset = step.assetOut.chainAsset
        if (received != null && asset != null) {
            rows += Row(
                title = R.string.swap_history_received,
                value = tokenFormatter.formatToken(received, asset.symbol),
                secondary = chains[asset.chainId]?.name ?: asset.chainId,
            )
        }
        return rows
    }

    private fun stateLabel(state: SwapStepExecution.State?): String {
        val label = when (state) {
            null -> R.string.swap_history_not_started
            SwapStepExecution.State.Signing -> R.string.swap_history_signing
            SwapStepExecution.State.NotSubmitted -> R.string.swap_history_not_submitted
            SwapStepExecution.State.SubmissionUnknown -> R.string.swap_execution_unknown_title
            SwapStepExecution.State.AwaitingExecution -> R.string.swap_history_awaiting_execution
            SwapStepExecution.State.OriginExecuted -> R.string.swap_history_origin_executed
            SwapStepExecution.State.Failed -> R.string.common_failed
            SwapStepExecution.State.DeliveryFailed -> R.string.swap_history_delivery_failed
            is SwapStepExecution.State.Completed -> R.string.common_completed
        }
        return resourceManager.getString(label)
    }
}
