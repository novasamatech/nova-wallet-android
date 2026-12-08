package io.novafoundation.nova.feature_swap_impl.presentation.execution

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
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.toRouteStop
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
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
        val fee = operation.fee.segments.first().submissionFee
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
        val quotedRate = receiveAsset.amountFromPlanks(quote.amountOut).divide(payAsset.amountFromPlanks(quote.amountIn), MathContext.DECIMAL128)
        val executedRate = execution.actualReceiveAmount?.takeIf { execution.status == Status.COMPLETED && paid.signum() > 0 }?.let {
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
        fun result(title: Int, message: String?, action: Action, transaction: String? = null): Content.Result =
            Content.Result(resourceManager.getString(title), date, message, action, transaction)

        return when (order.status) {
            Status.AWAITING_DEPOSIT -> Content.Running(
                Stage.DEPOSIT,
                resourceManager.getString(R.string.swap_execution_operations_progress, 1, 3),
                resourceManager.getString(R.string.swap_execution_progress_transfer_label, pay, ExchangerAAssetExchange.DISPLAY_NAME),
                depositMillis?.milliseconds,
                stages(0),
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
                Stage.UNKNOWN,
                resourceManager.getString(R.string.swap_execution_unknown_title),
                resourceManager.getString(R.string.swap_order_deposit_unknown),
                null,
                emptyList()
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
            Status.ON_HOLD -> result(R.string.common_failed, resourceManager.getString(R.string.swap_external_hold_message), Action.ContactSupport)
        }
    }

    private fun stages(current: Int): List<SwapProgressModel.Step> {
        val labels = listOf(R.string.swap_external_deposit_stage, R.string.swap_external_confirmation_stage, R.string.swap_external_payout_stage)
        return labels.mapIndexed { index, label ->
            val status = if (index < current) SwapProgressModel.StepStatus.COMPLETED else SwapProgressModel.StepStatus.PENDING
            SwapProgressModel.Step(resourceManager.getString(label), status, hasTransaction = false)
        }
    }
}
