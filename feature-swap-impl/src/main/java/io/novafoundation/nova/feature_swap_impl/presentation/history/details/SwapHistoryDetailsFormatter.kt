package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.history.route
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Appearance
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.math.MathContext
import javax.inject.Inject

internal class SwapHistoryDetailsFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val swapRateFormatter: SwapRateFormatter,
    private val historyFormatter: SwapHistoryFormatter,
    private val amountsFormatter: SwapHistoryAmountsFormatter,
    private val completedOperationsFormatter: SwapCompletedOperationsFormatter,
    private val externalDetailsFormatter: ExternalSwapDetailsFormatter,
) {

    fun format(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        accounts: List<Row>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
    ): SwapHistoryDetailsModel {
        val orderState = record.latestOrderAttempt?.state
        val external = record.externalExecution?.let { externalDetailsFormatter.format(it, chains) }
        val orderMessage = when (orderState) {
            ExternalSwapHistoryState.CreationPending -> resourceManager.getString(R.string.swap_order_creation_unknown)
            ExternalSwapHistoryState.Creating, is ExternalSwapHistoryState.Created, null -> external?.message
        }
        val button = button(record)
        val partialMessage = when {
            record.status != SwapHistoryRecord.Status.PARTIALLY_COMPLETED -> null
            button is SwapHistoryDetailsModel.Button.Continue -> resourceManager.getString(R.string.swap_remaining_review)
            else -> resourceManager.getString(R.string.swap_history_unsubmitted_remainder)
        }
        val warning = if (record.isTrackingUnavailable) resourceManager.getString(R.string.swap_tracking_unavailable) else null
        val simulated = record.simulation != ChangeNowSimulation.DISABLED
        val simulationNotice = if (simulated) resourceManager.getString(R.string.swap_simulation_history_notice, record.simulation.name) else null
        return SwapHistoryDetailsModel(
            date = record.createdAt?.let(resourceManager::formatDateTime),
            appearance = appearance(record.status),
            status = historyFormatter.status(record.status, simulated = simulated),
            message = listOfNotNull(simulationNotice, orderMessage, partialMessage).joinToString("\n\n").ifEmpty { null },
            warning = listOfNotNull(warning, external?.warning).joinToString("\n\n").ifEmpty { null },
            stages = external?.stages.orEmpty(),
            completedOperations = completedOperationsFormatter.format(record, chains),
            rate = rate(record),
            route = record.steps.route().toRouteModel(chains),
            fee = amountsFormatter.fee(record, prices),
            accounts = accounts,
            transactions = transactions(record, chains, external),
            support = external?.support,
            amount = amountsFormatter.amount(record, chains, prices),
            assets = amountsFormatter.assets(record, chains, prices),
            button = button,
        )
    }

    private fun button(record: SwapHistoryRecord): SwapHistoryDetailsModel.Button? {
        if (record.continuation is SwapContinuation.Available) return SwapHistoryDetailsModel.Button.Continue(record.id)
        val repeat = record.repeatParams() ?: return null
        val payload = repeat.toPayload(record.id.metaAccountId, record.slippage)
        return SwapHistoryDetailsModel.Button.Repeat(id = record.id, payload = payload)
    }

    private fun appearance(status: SwapHistoryRecord.Status): Appearance = when (status) {
        SwapHistoryRecord.Status.PENDING -> Appearance.PENDING
        SwapHistoryRecord.Status.COMPLETED -> Appearance.COMPLETED
        SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.EXPIRED -> Appearance.FAILED
        SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> Appearance.WARNING
        SwapHistoryRecord.Status.REFUNDED -> Appearance.REFUNDED
        SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PARTIALLY_COMPLETED -> Appearance.IDLE
    }

    private fun rate(record: SwapHistoryRecord): SwapHistoryDetailsModel.Rate? {
        val input = record.steps.first().assetIn.chainAsset ?: return null
        val output = record.steps.last().assetOut.chainAsset ?: return null
        val pay = record.pay
        if (!pay.amount.isPositive) return null
        val receive = record.receive
        val amount = when (receive) {
            is SwapHistoryReceive.Estimated -> receive.amount
            is SwapHistoryReceive.Received -> receive.amount
            is SwapHistoryReceive.Refunded, SwapHistoryReceive.Unknown -> return null
        }
        val isEstimate = pay is SwapHistoryPay.Estimated || receive is SwapHistoryReceive.Estimated
        val description = if (isEstimate && record.steps.last() is SwapHistoryStep.ExchangerA) {
            SwapRateDescriptionMode.Floating(novaFeePercentDisplay = null)
        } else {
            SwapRateDescriptionMode.Default
        }
        val rate = amount.divide(pay.amount, MathContext.DECIMAL128)
        return SwapHistoryDetailsModel.Rate(
            value = swapRateFormatter.format(rate, input, output, isEstimate = isEstimate),
            description = description,
        )
    }

    private fun transactions(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        external: ExternalSwapDetails?,
    ): List<Row> = buildList {
        record.steps.filterIsInstance<SwapHistoryStep.OnChain>().forEach { step ->
            val execution = step.execution ?: return@forEach
            val hash = execution.signedHash ?: return@forEach
            val chain = chains[execution.chainId]
            val action = if (chain == null) Action.Copy(hash) else Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
            add(
                Row(
                    title = R.string.common_transaction_id,
                    value = hash.ellipsizeMiddle(4),
                    secondary = resourceManager.getString(R.string.swap_operations_summary, chain?.name ?: execution.chainId, stateLabel(execution.state)),
                    action = action,
                )
            )
            execution.destinationBlockHash?.let { blockHash ->
                val chainId = execution.destinationChainId ?: step.assetOut.id.chainId
                add(
                    Row(
                        title = R.string.swap_history_receiving_block,
                        value = blockHash.ellipsizeMiddle(4),
                        secondary = chains[chainId]?.name ?: chainId,
                        action = Action.Copy(blockHash),
                    )
                )
            }
        }
        addAll(external?.rows.orEmpty())
    }

    private fun stateLabel(state: SwapStepExecution.State): String {
        val label = when (state) {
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
