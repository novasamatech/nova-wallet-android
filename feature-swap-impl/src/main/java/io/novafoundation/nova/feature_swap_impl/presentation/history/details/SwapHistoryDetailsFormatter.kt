package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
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
import javax.inject.Inject

internal class SwapHistoryDetailsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val tokenFormatter: TokenFormatter,
    private val historyFormatter: SwapHistoryFormatter,
    private val externalDetailsFormatter: ExternalSwapDetailsFormatter,
) {

    fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): SwapHistoryDetailsModel {
        val orderState = (record.steps.last() as? SwapHistoryStep.ExchangerA)?.latestAttempt?.state
        val external = when (orderState) {
            is ExternalSwapHistoryState.Created -> externalDetailsFormatter.format(orderState.execution, chains)
            ExternalSwapHistoryState.CreationPending, null -> null
        }
        val pay = historyFormatter.formatPay(record.pay, historyFormatter.symbol(record.assetIn, chains))
        val receive = when (val receive = record.receive) {
            is SwapHistoryReceive.Received -> tokenFormatter.formatToken(receive.amount, historyFormatter.symbol(record.assetOut, chains))
            is SwapHistoryReceive.Estimated -> tokenFormatter.formatToken(receive.amount, historyFormatter.symbol(record.assetOut, chains))
            is SwapHistoryReceive.Refunded -> tokenFormatter.formatToken(receive.amount, historyFormatter.symbol(record.assetIn, chains))
            SwapHistoryReceive.Unknown -> "—"
        }
        val rows = buildList {
            if (external != null) {
                addAll(external.rows)
            } else {
                val payTitle = if (record.pay is SwapHistoryPay.Estimated) R.string.swap_history_estimated_pay else R.string.swap_field_asset_from_title
                add(Row(payTitle, pay))
                val receiveTitle = if (record.receive is SwapHistoryReceive.Estimated) {
                    R.string.swap_history_estimated_receive
                } else {
                    R.string.swap_history_received
                }
                add(Row(receiveTitle, receive))
            }
            record.createdAt?.let { add(Row(R.string.common_date, resourceManager.formatDateTime(it))) }
            record.steps.forEachIndexed { index, step ->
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
                when (step) {
                    is SwapHistoryStep.OnChain -> addAll(transactionRows(step, chains))
                    is SwapHistoryStep.ExchangerA -> Unit
                }
            }
        }
        return SwapHistoryDetailsModel(
            status = historyFormatter.status(record.status),
            message = when (orderState) {
                ExternalSwapHistoryState.CreationPending -> resourceManager.getString(R.string.swap_order_creation_unknown)
                is ExternalSwapHistoryState.Created, null -> external?.message
            },
            rows = rows,
            support = external?.support,
            amount = external?.amount ?: AmountModel(pay, null),
            assets = external?.assets,
        )
    }

    private fun transactionRows(step: SwapHistoryStep.OnChain, chains: Map<ChainId, Chain>): List<Row> {
        val execution = step.execution ?: return emptyList()
        val hash = execution.signedHash ?: return emptyList()
        val chain = chains[execution.chainId]
        val action = if (chain == null) Action.Copy(hash) else Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
        return listOf(Row(title = R.string.transaction_details_hash_title, value = hash, secondary = stateLabel(execution.state), action = action))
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
            is SwapStepExecution.State.Completed -> R.string.common_completed
        }
        return resourceManager.getString(label)
    }
}
