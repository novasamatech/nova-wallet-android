package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.route
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteModel
import io.novafoundation.nova.runtime.multiNetwork.chainsById
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

internal class ExternalSwapExecutionFormatter @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val assetsFormatter: SwapRecordAssetsFormatter,
    private val onChainFormatter: OnChainSwapExecutionFormatter,
    private val tokenRepository: TokenRepository,
    private val tokenFormatter: TokenFormatter,
    private val swapRateFormatter: SwapRateFormatter,
    private val executionTimeFormatter: SwapExecutionTimeFormatter,
    private val resourceManager: ResourceManager,
) {

    suspend fun format(
        progress: SwapExecutionProgress.Order,
        operation: SwapOperationPayload,
        depositMillisRemaining: Long?,
    ): ExternalSwapExecutionModel {
        val record = progress.record
        val execution = progress.execution
        val chains = chainRegistry.chainsById()
        val input = record.steps.first().assetIn.chainAsset
        val output = record.steps.last().assetOut.chainAsset
        val deposit = record.steps.last().assetIn.chainAsset
        val fee = operation.fee.segments.last().submissionFee
        val feeAsset = chains[fee.asset.chainId]?.assetsById?.get(fee.asset.chainAssetId)
        val quote = operation.quote
        val range = quote.route.lastOrNull()?.executionTime
        val estimate = quote.executionMillis?.let { durations ->
            SwapExecutionEstimate(
                atomicOperationsEstimates = durations.map { it.milliseconds },
                additionalBuffer = quote.executionBufferMillis.milliseconds,
                terminalTime = range?.let { it.minMillis.milliseconds..it.maxMillis.milliseconds },
            )
        }
        val executionTime = executionTimeFormatter.format(estimate)
        val pay = record.pay
        val receive = record.receive
        val executedRate = if (pay is SwapHistoryPay.Paid && receive is SwapHistoryReceive.Received) {
            rate(pay.amount, receive.amount, input, output)
        } else {
            null
        }
        val estimatedRate = if (receive is SwapHistoryReceive.Estimated) {
            rate(pay.amount, receive.amount, input, output)
        } else {
            rate(record.amountIn, record.estimatedAmountOut, input, output)
        }
        val depositSymbol = deposit?.symbol
        val unknown = resourceManager.getString(R.string.swap_history_unknown_token)
        fun depositAmount(amount: BigDecimal): String {
            return depositSymbol?.let { tokenFormatter.formatToken(amount, it).toString() } ?: unknown
        }

        return ExternalSwapExecutionModel(
            assets = assetsFormatter.format(
                record = record,
                chains = chains,
                payToken = input?.let { tokenRepository.getTokenOrNull(it) },
                receiveToken = output?.let { tokenRepository.getTokenOrNull(it) },
            ),
            rate = estimatedRate ?: "—",
            executedRate = executedRate,
            route = record.steps.route().toRouteModel(chains),
            fee = feeAsset?.let { tokenFormatter.formatToken(fee.amount, it) } ?: "—",
            recipient = execution.payoutAddress,
            executionTime = executionTime,
            exchangeId = execution.orderId,
            content = formatContent(
                order = execution,
                pay = depositAmount(execution.payAmount),
                receiveSymbol = output?.symbol?.value ?: unknown,
                refund = execution.refundAmount?.let(::depositAmount),
                executionTime = executionTime,
                depositMillis = depositMillisRemaining,
                recoveryAction = if (record.needsTrackingRecovery) Action.ShowHistory(record.id) else null,
            ),
            depositTransaction = if (execution.isSimulated) null else execution.signedHash ?: execution.depositTxHash,
            providerDepositTransaction = execution.depositTxHash?.takeIf {
                !execution.isSimulated && execution.signedHash != null && it != execution.signedHash
            },
            repeat = record.repeatParams(),
            completedSteps = onChainFormatter.completedSteps(record, chains),
            trackingUnavailable = record.isTrackingUnavailable,
            isSimulated = execution.isSimulated,
        )
    }

    private fun rate(pay: BigDecimal, receive: BigDecimal, input: Chain.Asset?, output: Chain.Asset?): String? {
        if (input == null || output == null || !pay.isPositive) return null
        return swapRateFormatter.format(receive.divide(pay, MathContext.DECIMAL128), input, output)
    }

    internal fun formatContent(
        order: ExternalSwapExecution,
        pay: String,
        receiveSymbol: String,
        refund: String?,
        executionTime: String?,
        depositMillis: Long?,
        recoveryAction: Action.ShowHistory? = null,
    ): Content {
        val date = order.updatedAt?.let { resourceManager.formatDateTime(it.time) }
        fun result(title: Int, message: String?, action: Action, transaction: String? = null): Content.Result {
            val resultMessage = if (order.isSimulated) {
                listOfNotNull(message, resourceManager.getString(R.string.swap_simulation_repeat_notice)).joinToString("\n\n")
            } else {
                message
            }
            val resultAction = if (order.isSimulated && action == Action.ContactSupport) Action.Close else action
            return Content.Result(
                title = resourceManager.getString(title),
                date = date,
                message = resultMessage,
                action = resultAction,
                transaction = transaction.takeUnless { order.isSimulated },
            )
        }

        return when (order.progressStatus) {
            Status.AWAITING_DEPOSIT -> Content.Running(
                stage = Stage.DEPOSIT,
                progress = resourceManager.getString(R.string.swap_execution_operations_progress, 1, 3),
                message = depositMessage(order, pay),
                countdown = depositMillis?.takeUnless { order.isSimulated }?.milliseconds,
                steps = stages(0),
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
                    steps = stages(if (confirming) 1 else 2),
                )
            }
            Status.UNKNOWN -> Content.Running(
                stage = Stage.UNKNOWN,
                progress = resourceManager.getString(R.string.swap_execution_unknown_title),
                message = resourceManager.getString(
                    if (order.hasProviderDeposit) R.string.swap_order_deposit_submitted else R.string.swap_order_deposit_unknown
                ),
                countdown = null,
                steps = stages(if (order.hasProviderDeposit) 1 else 0),
                canClose = order.hasProviderDeposit,
                action = recoveryAction,
            )
            Status.COMPLETED -> result(
                R.string.common_completed,
                null,
                Action.ViewToken(resourceManager.getString(R.string.swap_external_view_token, receiveSymbol))
            )
            Status.DEPOSIT_BLOCKED -> result(R.string.swap_history_deposit_blocked, null, Action.ContactSupport)
            Status.DEPOSIT_FAILED -> result(
                R.string.common_failed,
                resourceManager.getString(R.string.swap_external_deposit_failed, pay),
                Action.Retry,
                order.signedHash
            )
            Status.REFUNDED -> {
                val message = refund?.let { resourceManager.getString(R.string.swap_external_refunded_amount, it) }
                result(R.string.swap_external_refunded, message, Action.Retry, order.refundTxHash)
            }
            Status.EXPIRED -> result(R.string.common_expired, resourceManager.getString(R.string.swap_external_expired_message), Action.Retry)
            Status.FAILED -> result(R.string.common_failed, resourceManager.getString(R.string.swap_external_failed_message), Action.ContactSupport)
            Status.ON_HOLD -> Content.Running(
                stage = Stage.ON_HOLD,
                progress = resourceManager.getString(R.string.swap_history_on_hold),
                message = resourceManager.getString(R.string.swap_external_hold_message),
                countdown = null,
                steps = stages(1),
                action = Action.ContactSupport.takeUnless { order.isSimulated },
            )
        }
    }

    private fun depositMessage(order: ExternalSwapExecution, pay: String): String = when (order.depositState) {
        DepositState.Simulated -> resourceManager.getString(R.string.swap_simulation_waiting)
        DepositState.ReadyToSubmit -> resourceManager.getString(R.string.swap_order_deposit_pending)
        DepositState.Signing -> resourceManager.getString(R.string.swap_order_deposit_signing)
        DepositState.Submitting -> resourceManager.getString(R.string.swap_execution_progress_transfer_label, pay, ExchangerAAssetExchange.DISPLAY_NAME)
        DepositState.Submitted, DepositState.ProviderConfirmed -> resourceManager.getString(R.string.swap_order_deposit_submitted)
        DepositState.SubmissionUnknown -> resourceManager.getString(R.string.swap_order_deposit_unknown)
        DepositState.Rejected -> resourceManager.getString(R.string.swap_order_deposit_rejected)
        DepositState.Closed -> resourceManager.getString(R.string.swap_execution_progress_transfer_label, pay, ExchangerAAssetExchange.DISPLAY_NAME)
    }

    private fun stages(current: Int): List<SwapProgressModel.Step> {
        val labels = listOf(R.string.swap_external_deposit_stage, R.string.swap_external_confirmation_stage, R.string.swap_external_payout_stage)
        return labels.mapIndexed { index, label ->
            val status = if (index < current) SwapProgressModel.StepStatus.COMPLETED else SwapProgressModel.StepStatus.PENDING
            SwapProgressModel.Step(resourceManager.getString(label), status, hasTransaction = false)
        }
    }
}
