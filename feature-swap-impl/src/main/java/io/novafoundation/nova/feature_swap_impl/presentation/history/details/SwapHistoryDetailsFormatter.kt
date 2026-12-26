package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.history.route
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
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
    private val partsFormatter: SwapPartsFormatter,
    private val externalDetailsFormatter: ExternalSwapDetailsFormatter,
) {

    suspend fun format(
        record: SwapHistoryRecord,
        chains: Map<ChainId, Chain>,
        accounts: List<Row>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
        now: Long,
    ): SwapHistoryDetailsModel {
        val orderState = record.latestOrderAttempt?.state
        val external = record.externalExecution?.let { externalDetailsFormatter.format(it, chains) }
        val orderMessage = when (orderState) {
            ExternalSwapHistoryState.CreationPending -> resourceManager.getString(R.string.swap_order_creation_unknown)
            ExternalSwapHistoryState.Creating, is ExternalSwapHistoryState.Created, null -> external?.message
        }
        val unknownResult = record.hasUnknownDelayedResult(now)
        val unknownResultMessage = if (unknownResult) resourceManager.getString(R.string.swap_history_result_unknown_message) else null
        val button = button(record)
        val continuation = record.continuation as? SwapContinuation.Available
        val partialMessage = when {
            record.status != SwapHistoryRecord.Status.PARTIALLY_COMPLETED -> null
            continuation != null -> null
            else -> resourceManager.getString(R.string.swap_history_unsubmitted_remainder)
        }
        val warning = if (record.isTrackingUnavailable) resourceManager.getString(R.string.swap_tracking_unavailable) else null
        val simulated = record.simulation != ChangeNowSimulation.DISABLED
        val simulationNotice = if (simulated) resourceManager.getString(R.string.swap_simulation_history_notice, record.simulation.name) else null
        val parts = partsFormatter.format(
            record = record,
            chains = chains,
            external = external,
            now = now,
            endExclusive = continuation?.firstStep ?: record.steps.size,
        )
        return SwapHistoryDetailsModel(
            date = record.createdAt?.let(resourceManager::formatDateTime),
            appearance = if (unknownResult) Appearance.WARNING else appearance(record.status),
            status = historyFormatter.status(record, now),
            message = listOfNotNull(simulationNotice, orderMessage, partialMessage, unknownResultMessage).joinToString("\n\n").ifEmpty { null },
            warning = listOfNotNull(warning, external?.warning).joinToString("\n\n").ifEmpty { null },
            parts = parts,
            rate = rate(record),
            route = record.steps.route().toRouteModel(chains),
            fee = amountsFormatter.fee(record, prices),
            accounts = accounts,
            support = external?.support,
            amount = amountsFormatter.amount(record, chains, prices),
            assets = amountsFormatter.assets(record, chains, prices),
            button = button,
            continuation = continuation?.let { continuationCard(record, it, chains, prices, completedParts = parts.size) },
        )
    }

    private fun continuationCard(
        record: SwapHistoryRecord,
        continuation: SwapContinuation.Available,
        chains: Map<ChainId, Chain>,
        prices: Map<SwapHistoryPriceSource.Request, HistoricalToken>,
        completedParts: Int,
    ): SwapHistoryDetailsModel.Continuation {
        val remaining = record.steps.drop(continuation.firstStep)
        val provider = ExchangerAAssetExchange.DISPLAY_NAME
        val destination = chains[record.assetOut.chainId]?.name
        val exchange = destination?.let { resourceManager.getString(R.string.swap_history_pair, provider, it) } ?: provider
        val totalParts = completedParts + 1
        val title = if (completedParts == 0) exchange else resourceManager.getString(R.string.swap_part_title, totalParts, exchange)
        val progress = if (completedParts > 0) resourceManager.getString(R.string.swap_part_done, completedParts, totalParts) else null
        val subtitle = when (continuation.order) {
            is SwapContinuation.Order.CreationInterrupted -> R.string.swap_execution_unknown_title
            SwapContinuation.Order.New, is SwapContinuation.Order.Unpaid -> R.string.swap_ready_to_sign
        }
        return SwapHistoryDetailsModel.Continuation(
            progress = progress,
            title = title,
            subtitle = resourceManager.getString(subtitle),
            firstStep = continuation.firstStep,
            exchangeId = (continuation.order as? SwapContinuation.Order.Unpaid)?.execution?.orderId,
            route = remaining.route().toRouteModel(chains),
            fee = amountsFormatter.fee(record.copy(steps = remaining), prices),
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
}
