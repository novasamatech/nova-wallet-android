package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapStartPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.history.route
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.executionEstimate
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.ExternalSwapDetailsFormatter
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chainsById
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

internal class ExternalSwapExecutionFormatter @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val assetsFormatter: SwapRecordAssetsFormatter,
    private val partsFormatter: SwapPartsFormatter,
    private val externalDetailsFormatter: ExternalSwapDetailsFormatter,
    private val stagesFormatter: SwapStagesFormatter,
    private val tokenRepository: TokenRepository,
    private val tokenFormatter: TokenFormatter,
    private val swapRateFormatter: SwapRateFormatter,
    private val executionTimeFormatter: SwapExecutionTimeFormatter,
    private val resourceManager: ResourceManager,
    private val recipientFormatter: SwapExecutionRecipientFormatter,
    private val feeFormatter: SwapFeeFormatter,
) {

    suspend fun format(
        progress: SwapExecutionProgress.Order,
        operation: SwapOperationPayload,
        depositMillisRemaining: Long?,
        now: Long,
    ): ExternalSwapExecutionModel {
        val record = progress.record
        val execution = progress.execution
        val chains = chainRegistry.chainsById()
        val input = record.steps.first().assetIn.chainAsset
        val output = record.steps.last().assetOut.chainAsset
        val deposit = record.steps.last().assetIn.chainAsset
        val quote = operation.quote
        val executionTime = executionTimeFormatter.format(quote.executionEstimate())
        val pay = record.pay
        val receive = record.receive
        val executedRate = if (pay is SwapHistoryPay.Paid && receive is SwapHistoryReceive.Received) {
            rate(pay.amount, receive.amount, input, output, isEstimate = false)
        } else {
            null
        }
        val estimatedRate = if (receive is SwapHistoryReceive.Estimated) {
            rate(pay.amount, receive.amount, input, output, isEstimate = true)
        } else {
            rate(record.amountIn, record.estimatedAmountOut, input, output, isEstimate = true)
        }
        val depositSymbol = deposit?.symbol
        val unknown = resourceManager.getString(R.string.swap_history_unknown_token)
        fun depositAmount(amount: BigDecimal): String {
            return depositSymbol?.let { tokenFormatter.formatToken(amount, it).toString() } ?: unknown
        }

        val content = formatContent(
            order = execution,
            pay = depositAmount(execution.payAmount),
            receiveSymbol = output?.symbol?.value ?: unknown,
            refund = execution.refundAmount?.takeIf { it.isPositive }?.let(::depositAmount),
            executionTime = executionTime,
            depositMillis = depositMillisRemaining,
            recoveryAction = progress.recoveryAction(),
            showResultStages = record.steps.any { it is SwapHistoryStep.OnChain },
        )
        val recipient = if (content is Content.Running) {
            recipientFormatter.format(
                metaAccountId = record.id.metaAccountId,
                address = execution.payoutAddress,
                chain = chains[execution.receiveAsset.chainId],
            )
        } else {
            null
        }

        val start = operation.start
        val feeSubtitle = if (start is SwapStartPayload.Continue && start.firstStep > 0) {
            resourceManager.getString(R.string.swap_execution_resumed_fees)
        } else {
            null
        }

        return ExternalSwapExecutionModel(
            assets = assetsFormatter.format(
                record = record,
                chains = chains,
                payToken = input?.let { tokenRepository.getTokenOrNull(it) },
                receiveToken = output?.let { tokenRepository.getTokenOrNull(it) },
                receivedSign = AmountSign.NONE,
            ),
            rate = estimatedRate ?: "—",
            executedRate = executedRate,
            route = record.steps.route().toRouteModel(chains),
            fee = FeeDisplay(
                title = feeFormatter.formatConfirmedFee(operation.fee, chains),
                subtitle = feeSubtitle,
            ),
            recipient = recipient,
            executionTime = executionTime,
            exchangeId = execution.orderId,
            parts = partsFormatter.format(
                record = record,
                chains = chains,
                external = externalDetailsFormatter.format(execution, chains, includeExchangeId = content is Content.Running),
                now = now,
            ),
            content = content,
            depositTransaction = if (execution.isSimulated) null else execution.signedHash ?: execution.depositTxHash,
            providerDepositTransaction = execution.depositTxHash?.takeIf {
                !execution.isSimulated && execution.signedHash != null && it != execution.signedHash
            },
            repeat = record.repeatParams(),
            trackingUnavailable = record.isTrackingUnavailable,
            isSimulated = execution.isSimulated,
        )
    }

    private fun SwapExecutionProgress.Order.recoveryAction(): Action.ShowHistory? {
        val expiredWithUnknownDeposit = execution.status == Status.EXPIRED && execution.signedHash != null && !execution.hasProviderDeposit
        val lostTracking = execution.hasProviderDeposit && (record.isTrackingUnavailable || execution.status == Status.UNKNOWN)
        return if (record.needsTrackingRecovery || expiredWithUnknownDeposit || lostTracking) Action.ShowHistory(record.id) else null
    }

    private fun rate(pay: BigDecimal, receive: BigDecimal, input: Chain.Asset?, output: Chain.Asset?, isEstimate: Boolean): String? {
        if (input == null || output == null || !pay.isPositive) return null
        return swapRateFormatter.format(receive.divide(pay, MathContext.DECIMAL128), input, output, isEstimate = isEstimate)
    }

    internal fun formatContent(
        order: ExternalSwapExecution,
        pay: String,
        receiveSymbol: String,
        refund: String?,
        executionTime: String?,
        depositMillis: Long?,
        recoveryAction: Action.ShowHistory? = null,
        showResultStages: Boolean = false,
    ): Content {
        val date = order.updatedAt?.let { resourceManager.formatDateTime(it.time) }
        fun result(outcome: SwapExecutionOutcome, message: String?, action: Action, transaction: String? = null): Content.Result {
            val resultMessage = if (order.isSimulated) {
                listOfNotNull(message, resourceManager.getString(R.string.swap_simulation_repeat_notice)).joinToString("\n\n")
            } else {
                message
            }
            val resultAction = if (order.isSimulated && action == Action.ContactSupport) Action.Close else action
            return Content.Result(
                outcome = outcome,
                date = date,
                message = resultMessage,
                action = resultAction,
                transaction = transaction.takeUnless { order.isSimulated },
                historyAction = recoveryAction.takeIf { outcome == SwapExecutionOutcome.ON_HOLD },
                stages = if (showResultStages) stagesFormatter.format(order, refund) else emptyList(),
            )
        }

        return when (order.progressStatus) {
            Status.AWAITING_DEPOSIT -> Content.Running(
                stage = Stage.DEPOSIT,
                progress = resourceManager.getString(R.string.swap_execution_operations_progress, 1, 3),
                message = stagesFormatter.depositMessage(order, pay),
                countdown = depositMillis?.takeIf { it > 0 && !order.isSimulated }?.milliseconds,
                stages = stagesFormatter.format(order),
                canClose = order.isSimulated,
                action = recoveryAction,
            )
            Status.CONFIRMING, Status.EXCHANGING -> {
                val confirming = order.progressStatus == Status.CONFIRMING
                val activeStage = if (confirming) Stage.CONFIRMATION else Stage.PAYOUT
                val progress = resourceManager.getString(R.string.swap_execution_operations_progress, if (confirming) 2 else 3, 3)
                val label = if (!confirming && executionTime != null) "$progress · $executionTime" else progress
                val stageLabel = if (confirming) R.string.swap_external_confirmation_stage else R.string.swap_external_payout_stage
                Content.Running(
                    stage = activeStage,
                    progress = label,
                    message = resourceManager.getString(stageLabel),
                    countdown = null,
                    stages = stagesFormatter.format(order),
                    action = recoveryAction,
                )
            }
            Status.UNKNOWN -> Content.Running(
                stage = Stage.UNKNOWN,
                progress = resourceManager.getString(R.string.swap_execution_unknown_title),
                message = resourceManager.getString(
                    if (order.hasProviderDeposit) R.string.swap_order_deposit_submitted else R.string.swap_order_deposit_unknown
                ),
                countdown = null,
                stages = stagesFormatter.format(order),
                canClose = order.hasProviderDeposit,
                action = recoveryAction,
            )
            Status.COMPLETED -> result(
                SwapExecutionOutcome.COMPLETED,
                null,
                Action.ViewToken(resourceManager.getString(R.string.swap_external_view_token, receiveSymbol))
            )
            Status.DEPOSIT_BLOCKED -> result(
                SwapExecutionOutcome.DEPOSIT_BLOCKED,
                resourceManager.getString(R.string.swap_order_deposit_blocked),
                Action.ContactSupport
            )
            Status.DEPOSIT_FAILED -> {
                val reason = if (order.signedHash == null) R.string.swap_external_deposit_failed else R.string.swap_external_deposit_rejected
                result(SwapExecutionOutcome.FAILED, resourceManager.getString(reason, pay), Action.Retry, order.signedHash)
            }
            Status.REFUNDED -> {
                val message = refund?.let { resourceManager.getString(R.string.swap_external_refunded_amount, it) }
                    ?: resourceManager.getString(R.string.swap_external_refund_pending_amount)
                result(SwapExecutionOutcome.REFUNDED, message, Action.Retry, order.refundTxHash)
            }
            Status.EXPIRED -> when {
                order.hasProviderDeposit -> result(
                    SwapExecutionOutcome.EXPIRED,
                    resourceManager.getString(R.string.swap_external_failed_message),
                    Action.ContactSupport
                )
                order.signedHash != null -> result(
                    SwapExecutionOutcome.EXPIRED,
                    resourceManager.getString(R.string.swap_external_expired_unknown),
                    recoveryAction ?: Action.ContactSupport
                )
                else -> result(SwapExecutionOutcome.EXPIRED, resourceManager.getString(R.string.swap_external_expired_message), Action.Retry)
            }
            Status.FAILED -> result(SwapExecutionOutcome.FAILED, resourceManager.getString(R.string.swap_external_failed_message), Action.ContactSupport)
            // The hold uses the outcome layout while the order continues to be observed.
            Status.ON_HOLD -> result(SwapExecutionOutcome.ON_HOLD, resourceManager.getString(R.string.swap_external_hold_message), Action.ContactSupport)
        }
    }
}
