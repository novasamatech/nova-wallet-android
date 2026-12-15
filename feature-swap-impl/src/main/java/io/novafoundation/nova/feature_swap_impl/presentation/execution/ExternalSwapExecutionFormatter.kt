package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.data.mappers.mapChainToUi
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteStop
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

internal class ExternalSwapExecutionFormatter @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val assetIconProvider: AssetIconProvider,
    private val tokenRepository: TokenRepository,
    private val amountFormatter: AmountFormatter,
    private val tokenFormatter: TokenFormatter,
    private val swapRateFormatter: SwapRateFormatter,
    private val executionTimeFormatter: SwapExecutionTimeFormatter,
    private val resourceManager: ResourceManager,
) {

    suspend fun format(execution: ExternalSwapExecution, operation: SwapOperationPayload, depositMillisRemaining: Long?): ExternalSwapExecutionModel {
        val (payChain, payAsset) = chainRegistry.chainWithAsset(execution.payAsset)
        val (receiveChain, receiveAsset) = chainRegistry.chainWithAsset(execution.receiveAsset)
        val paid = execution.actualPayAmount ?: execution.payAmount
        val paidOut = when (execution.status) {
            Status.COMPLETED, Status.FAILED, Status.REFUNDED, Status.EXPIRED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> execution.actualReceiveAmount
            Status.CONFIRMING, Status.EXCHANGING, Status.AWAITING_DEPOSIT, Status.ON_HOLD, Status.UNKNOWN -> execution.expectedReceiveAmount
        }
        val fee = operation.fee.segments.last().submissionFee
        val feeAsset = chainRegistry.asset(fee.asset.fullChainAssetId)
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
        val quotedRate = execution.expectedReceiveAmount.divide(execution.payAmount, MathContext.DECIMAL128)
        val executedRate = execution.actualReceiveAmount?.takeIf { execution.status == Status.COMPLETED && paid.isPositive }?.let {
            swapRateFormatter.format(it.divide(paid, MathContext.DECIMAL128), payAsset, receiveAsset)
        }

        return ExternalSwapExecutionModel(
            assets = SwapAssetsView.Model(
                assetCard(payChain, payAsset, paid),
                assetCard(receiveChain, receiveAsset, paidOut, completed = execution.status == Status.COMPLETED)
            ),
            rate = swapRateFormatter.format(quotedRate, payAsset, receiveAsset),
            executedRate = executedRate,
            route = SwapRouteModel(listOf(payChain.toRouteStop(), SwapRouteModel.Stop(ExchangerAAssetExchange.DISPLAY_NAME), receiveChain.toRouteStop())),
            fee = tokenFormatter.formatToken(fee.amount, feeAsset),
            recipient = execution.payoutAddress,
            executionTime = executionTime,
            exchangeId = execution.orderId,
            content = formatContent(
                order = execution,
                pay = tokenFormatter.formatToken(execution.payAmount, payAsset.symbol).toString(),
                receiveSymbol = receiveAsset.symbol.value,
                refund = execution.refundAmount?.let { tokenFormatter.formatToken(it, payAsset.symbol).toString() },
                executionTime = executionTime,
                depositMillis = depositMillisRemaining,
            ),
            depositTransaction = if (execution.isSimulated) null else execution.signedHash ?: execution.depositTxHash,
            providerDepositTransaction = execution.depositTxHash?.takeIf {
                !execution.isSimulated && execution.signedHash != null && it != execution.signedHash
            },
            repeat = execution.repeatParams(payAsset),
            isSimulated = execution.isSimulated,
        )
    }

    private suspend fun assetCard(chain: Chain, asset: Chain.Asset, amount: BigDecimal?, completed: Boolean = false): SwapAssetView.Model {
        val amountModel = if (amount == null) {
            AmountModel("— ${asset.symbol.value}", null)
        } else {
            val token = tokenRepository.getTokenOrNull(asset)
            val sign = if (completed) AmountSign.POSITIVE else AmountSign.NONE
            if (token == null) {
                AmountModel(tokenFormatter.formatToken(amount, asset.symbol, TokenConfig(tokenAmountSign = sign)), null)
            } else {
                amountFormatter.formatAmountToAmountModel(amount, token, AmountConfig(includeZeroFiat = false, tokenAmountSign = sign, estimatedFiat = true))
            }
        }
        return SwapAssetView.Model(assetIconProvider.getAssetIconOrFallback(asset), amountModel, mapChainToUi(chain))
    }

    internal fun formatContent(
        order: ExternalSwapExecution,
        pay: String,
        receiveSymbol: String,
        refund: String?,
        executionTime: String?,
        depositMillis: Long?,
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

        return when (order.status) {
            Status.AWAITING_DEPOSIT -> Content.Running(
                stage = Stage.DEPOSIT,
                progress = resourceManager.getString(R.string.swap_execution_operations_progress, 1, 3),
                message = depositMessage(order, pay),
                countdown = depositMillis?.takeUnless { order.isSimulated }?.milliseconds,
                steps = stages(0),
                canClose = order.isSimulated || order.signedHash != null || order.depositTxHash != null,
            )
            Status.CONFIRMING, Status.EXCHANGING -> {
                val confirming = order.status == Status.CONFIRMING
                val stage = if (confirming) Stage.CONFIRMATION else Stage.PAYOUT
                val progress = resourceManager.getString(R.string.swap_execution_operations_progress, if (confirming) 2 else 3, 3)
                val label = if (!confirming && executionTime != null) "$progress · $executionTime" else progress
                val stageLabel = if (confirming) R.string.swap_external_confirmation_stage else R.string.swap_external_payout_stage
                Content.Running(stage, label, resourceManager.getString(stageLabel), null, stages(if (confirming) 1 else 2))
            }
            Status.UNKNOWN -> Content.Running(
                stage = Stage.UNKNOWN,
                progress = resourceManager.getString(R.string.swap_execution_unknown_title),
                message = resourceManager.getString(R.string.swap_order_deposit_unknown),
                countdown = null,
                steps = stages(if (order.depositTxHash != null || order.actualPayAmount?.isPositive == true) 1 else 0),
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
        DepositState.Submitted -> resourceManager.getString(R.string.swap_order_deposit_submitted)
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
