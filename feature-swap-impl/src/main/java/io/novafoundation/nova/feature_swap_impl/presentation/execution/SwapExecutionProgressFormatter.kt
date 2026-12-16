package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsFormatter
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionButton
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Details
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Summary
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.assetOrNull
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import java.math.BigDecimal
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.runtime.multiNetwork.chainsById
import javax.inject.Inject
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.common.utils.formatting.format
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation

internal class SwapExecutionProgressFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val chainRegistry: ChainRegistry,
    private val externalFormatter: ExternalSwapExecutionFormatter,
    private val assetsFormatter: SwapRecordAssetsFormatter,
    private val completedOperationsFormatter: SwapCompletedOperationsFormatter,
    private val planFormatter: SwapExecutionPlanFormatter,
    private val onChainFormatter: OnChainSwapExecutionFormatter,
    private val tokenFormatter: TokenFormatter,
) {

    fun simulationMessage(simulation: ChangeNowSimulation): String? {
        if (simulation == ChangeNowSimulation.DISABLED) return null

        return resourceManager.getString(R.string.swap_simulation_tracking_notice, simulation.name)
    }

    suspend fun inProgress(step: SwapProgressStep, state: SwapState): SwapExecutionProgressModel {
        return onChain(onChainFormatter.inProgress(step, state))
    }

    suspend fun outcome(state: SwapState, checkpoint: SwapExecutionSavedState): SwapExecutionProgressModel {
        return onChain(onChainFormatter.outcome(state, checkpoint))
    }

    suspend fun failureMessage(failure: SwapExecutionProgress.TransactionFailed): String = onChainFormatter.failureMessage(failure)

    fun onChain(model: SwapProgressModel): SwapExecutionProgressModel = when (model) {
        is SwapProgressModel.InProgress -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.common_do_not_close_app),
            subtitle = model.stepDescription,
            subtitleColor = R.color.button_text_accent,
            timer = model.remainingTime?.let { ExecutionTimerView.State.CountdownTimer(it) },
            progress = model.operationsLabel,
            stages = planFormatter.inProgress(model.stepIndex),
            shimmer = true,
        )
        is SwapProgressModel.Completed -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.common_completed),
            titleColor = R.color.text_positive,
            subtitle = model.at,
            timer = ExecutionTimerView.State.Success,
            progress = model.operationsLabel,
            stages = planFormatter.completed(),
            primaryButton = button(R.string.common_done, Action.Close),
        )
        is SwapProgressModel.Failed -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.common_failed),
            titleColor = R.color.text_negative,
            subtitle = model.at,
            timer = ExecutionTimerView.State.Error,
            progress = model.reason,
            progressColor = R.color.text_primary,
            errorBackground = true,
            steps = model.steps,
            primaryButton = if (model.canRetry) button(R.string.common_try_again, Action.Retry) else button(R.string.common_done, Action.Close),
        )
        is SwapProgressModel.Interrupted -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.swap_execution_unknown_title),
            titleColor = R.color.text_warning,
            subtitle = model.at,
            timer = ExecutionTimerView.State.Error,
            progress = model.reason,
            steps = model.steps,
            primaryButton = button(R.string.common_done, Action.Close),
        )
    }

    suspend fun order(progress: SwapExecutionProgress.Order, operation: SwapOperationPayload, startedAt: Long): SwapExecutionProgressModel {
        val remaining = progress.estimatedDepositMillis?.takeIf { it > 0 }?.let { estimate ->
            (startedAt + estimate - System.currentTimeMillis()).coerceIn(0, estimate)
        }
        return external(externalFormatter.format(progress, operation, remaining))
    }

    fun external(model: ExternalSwapExecutionModel): SwapExecutionProgressModel = when (val content = model.content) {
        is Content.Running -> externalProgress(model, content)
        is Content.Result -> externalResult(model, content)
    }

    fun reviewOrder(state: SwapExecutionProgress.ReviewOrder): SwapExecutionProgressModel {
        val (message, status) = when (state.reason) {
            SwapExecutionProgress.ReviewOrder.Reason.CREATION_UNKNOWN -> R.string.swap_order_creation_unknown to SwapStageStatus.UNKNOWN
            SwapExecutionProgress.ReviewOrder.Reason.UNPAID -> R.string.swap_order_deposit_pending to SwapStageStatus.UPCOMING
        }

        return awaitingConfirmation(
            message = resourceManager.getString(message),
            action = Action.ReviewRemaining(state.id),
            stages = planFormatter.deposit(status),
        )
    }

    fun deposit(state: SwapExecutionProgress.Deposit): SwapExecutionProgressModel = when (state) {
        SwapExecutionProgress.Deposit.PREPARING -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.common_do_not_close_app),
            progress = resourceManager.getString(R.string.swap_execution_preparing),
            timer = ExecutionTimerView.State.Indeterminate,
            stages = planFormatter.deposit(SwapStageStatus.ACTIVE),
            shimmer = true,
            keepScreenOn = true,
        )
        SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION -> awaitingConfirmation(
            message = resourceManager.getString(R.string.swap_order_deposit_pending),
            stages = planFormatter.deposit(SwapStageStatus.UPCOMING),
        )
        SwapExecutionProgress.Deposit.SIGNING -> SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.common_do_not_close_app),
            progress = resourceManager.getString(R.string.swap_order_deposit_signing),
            timer = ExecutionTimerView.State.Indeterminate,
            stages = planFormatter.deposit(SwapStageStatus.ACTIVE),
            shimmer = true,
            keepScreenOn = true,
        )
        SwapExecutionProgress.Deposit.BLOCKED -> error(
            message = resourceManager.getString(R.string.swap_order_deposit_blocked),
            stages = planFormatter.deposit(SwapStageStatus.FAILED),
        )
    }

    suspend fun outsideLimits(state: SwapExecutionProgress.OutsideLimits, operation: SwapOperationPayload): SwapExecutionProgressModel {
        val message = resourceManager.getString(
            R.string.swap_order_outside_limits,
            formatOrderAmount(state.payAmount, operation.quote.route.last().assetIn),
            formatOrderAmount(state.receiveAmount, operation.quote.assetOut)
        )
        return error(message = message, stages = planFormatter.deposit(SwapStageStatus.FAILED))
    }

    suspend fun remaining(state: SwapExecutionProgress.Remaining): SwapExecutionProgressModel {
        val chains = chainRegistry.chainsById()
        val record = state.route.record
        val credit = state.route.credit
        val chain = chains[credit.chainAssetId.chainId] ?: return interrupted()
        val asset = chain.assetsById[credit.chainAssetId.assetId] ?: return interrupted()
        val amount = tokenFormatter.formatToken(asset.amountFromPlanks(credit.amount), asset.symbol, TokenConfig(useAbbreviation = false))
        val message = when (state.reason) {
            SwapExecutionProgress.Remaining.Reason.REVIEW -> R.string.swap_remaining_review
            SwapExecutionProgress.Remaining.Reason.CREATION_UNKNOWN -> R.string.swap_order_creation_unknown
            SwapExecutionProgress.Remaining.Reason.REGION -> R.string.swap_region_unavailable
            SwapExecutionProgress.Remaining.Reason.BELOW_MINIMUM -> R.string.swap_remaining_below_minimum
            SwapExecutionProgress.Remaining.Reason.ABOVE_MAXIMUM -> R.string.swap_remaining_above_maximum
            SwapExecutionProgress.Remaining.Reason.UNAVAILABLE -> R.string.swap_remaining_unavailable
        }
        return SwapExecutionProgressModel(
            title = resourceManager.getString(R.string.swap_remaining_credit, amount, chain.name),
            completedOperations = completedOperationsFormatter.format(record, chains),
            stages = planFormatter.remaining(state, chains),
            subtitle = resourceManager.getString(message),
            primaryButton = button(R.string.common_continue, Action.ReviewRemaining(state.id)),
            secondaryButton = button(R.string.common_close, Action.Close),
            canClose = true,
            summary = Summary.Remaining(assetsFormatter.format(record, chains))
        )
    }

    fun failed(state: SwapExecutionProgress.Result.Failed): SwapExecutionProgressModel {
        if (state.stage == SwapExecutionProgress.Result.FailureStage.UNKNOWN) return interrupted()
        val message = when (state.error) {
            is WatchOnlySwapOrderException -> R.string.account_watch_key_missing_description
            is SwapRegionUnavailableException -> R.string.swap_region_unavailable
            is DelayedSwapDepositException -> R.string.swap_order_deposit_requires_immediate_signing
            else -> R.string.swap_order_submission_error
        }
        return error(resourceManager.getString(message))
    }

    fun preparing(restoring: Boolean = false): SwapExecutionProgressModel = SwapExecutionProgressModel(
        title = resourceManager.getString(R.string.common_do_not_close_app),
        progress = resourceManager.getString(R.string.swap_execution_preparing),
        timer = ExecutionTimerView.State.Indeterminate,
        stages = if (restoring) emptyList() else planFormatter.preparing(),
        summary = if (restoring) Summary.Hidden else Summary.Review,
        shimmer = true,
        keepScreenOn = true,
    )

    fun interrupted() = SwapExecutionProgressModel(
        title = resourceManager.getString(R.string.swap_execution_unknown_title),
        titleColor = R.color.text_warning,
        subtitle = resourceManager.getString(R.string.swap_execution_interrupted),
        primaryButton = button(R.string.common_close, Action.Close),
        canClose = true,
        summary = Summary.Hidden,
    )

    private fun error(message: String, stages: List<SwapStageModel> = emptyList()) = SwapExecutionProgressModel(
        title = resourceManager.getString(R.string.common_failed),
        subtitle = message,
        stages = stages,
        timer = ExecutionTimerView.State.Error,
        primaryButton = button(R.string.common_close, Action.Close),
        canClose = true,
    )

    private fun awaitingConfirmation(
        message: String,
        stages: List<SwapStageModel>,
        action: Action = Action.Confirm,
    ) = SwapExecutionProgressModel(
        title = resourceManager.getString(R.string.common_confirm),
        subtitle = message,
        stages = stages,
        primaryButton = button(R.string.common_confirm, action),
        secondaryButton = button(R.string.common_close, Action.Close),
        canClose = true,
    )

    fun missing(): SwapExecutionProgressModel = SwapExecutionProgressModel(
        title = resourceManager.getString(R.string.swap_external_order_unavailable),
        titleColor = R.color.text_secondary,
        primaryButton = button(R.string.common_close, Action.Close),
        canClose = true,
        summary = Summary.Hidden,
    )

    private fun externalProgress(model: ExternalSwapExecutionModel, progress: Content.Running): SwapExecutionProgressModel {
        val showHistory = progress.action is ExternalSwapExecutionModel.Action.ShowHistory
        val title = when {
            showHistory || progress.stage == Stage.UNKNOWN -> R.string.swap_execution_unknown_title
            progress.canClose -> R.string.swap_external_can_close
            else -> R.string.common_do_not_close_app
        }
        val timer = when {
            showHistory || progress.stage == Stage.UNKNOWN -> null
            progress.countdown != null -> ExecutionTimerView.State.CountdownTimer(duration = progress.countdown, indeterminateOnFinish = true)
            else -> ExecutionTimerView.State.Indeterminate
        }
        val warning = if (model.trackingUnavailable || showHistory) resourceManager.getString(R.string.swap_tracking_unavailable) else null
        return SwapExecutionProgressModel(
            title = resourceManager.getString(title),
            subtitle = progress.message,
            subtitleColor = R.color.button_text_accent,
            timer = timer,
            progress = progress.progress.takeUnless { progress.stage == Stage.UNKNOWN },
            completedOperations = model.completedOperations,
            stages = progress.stages,
            warning = warning,
            message = if (progress.canClose && warning == null) resourceManager.getString(R.string.swap_external_continues) else null,
            transaction = model.depositTransaction.takeIf { showHistory },
            providerTransaction = model.providerDepositTransaction.takeIf { showHistory },
            primaryButton = progress.action?.let { externalAction(model, it) },
            secondaryButton = if (progress.canClose) button(R.string.common_close, Action.Close) else null,
            canClose = progress.canClose,
            keepScreenOn = !progress.canClose && !showHistory,
            summary = model.details(),
        )
    }

    private fun externalResult(model: ExternalSwapExecutionModel, result: Content.Result): SwapExecutionProgressModel {
        val action = externalAction(model, result.action)
        val outcome = result.outcome
        val success = outcome == SwapExecutionOutcome.COMPLETED
        val error = outcome == SwapExecutionOutcome.FAILED || outcome == SwapExecutionOutcome.DEPOSIT_BLOCKED
        val showSupport = action.action is Action.ContactSupport
        return SwapExecutionProgressModel(
            title = resourceManager.getString(outcome.title),
            titleColor = outcome.titleColor,
            subtitle = result.date,
            header = outcome,
            progress = result.message,
            progressColor = if (error) R.color.text_primary else R.color.text_secondary,
            errorBackground = error,
            warning = result.historyAction?.let { resourceManager.getString(R.string.swap_tracking_unavailable) },
            completedOperations = model.completedOperations,
            stages = result.stages,
            transaction = result.transaction ?: model.depositTransaction.takeIf { action.action is Action.ShowHistory },
            supportId = model.exchangeId.takeIf { showSupport },
            primaryButton = if (success) button(R.string.common_done, Action.Close) else action,
            secondaryButton = if (success) action else result.historyAction?.let { externalAction(model, it) },
            canClose = true,
            summary = model.details(showExchangeId = !showSupport),
        )
    }

    private fun externalAction(model: ExternalSwapExecutionModel, action: ExternalSwapExecutionModel.Action): SwapExecutionButton = when (action) {
        is ExternalSwapExecutionModel.Action.ShowHistory -> button(R.string.swap_show_in_history, Action.ShowHistory(action.id))
        ExternalSwapExecutionModel.Action.Close -> button(R.string.common_done, Action.Close)
        is ExternalSwapExecutionModel.Action.ViewToken -> SwapExecutionButton(label = action.label, action = Action.ViewToken)
        ExternalSwapExecutionModel.Action.Retry -> when {
            model.repeat != null -> button(R.string.common_try_again, Action.RetryOrder(model.repeat))
            model.isSimulated -> button(R.string.common_done, Action.Close)
            else -> supportButton()
        }
        ExternalSwapExecutionModel.Action.ContactSupport -> supportButton()
    }

    private fun supportButton() = button(
        R.string.swap_external_contact_support,
        Action.ContactSupport(url = "https://support.changenow.io/hc/en-us/requests/new")
    )

    private fun ExternalSwapExecutionModel.details(showExchangeId: Boolean = false): Details {
        val displayedRate = when (val state = content) {
            is Content.Running -> rate
            is Content.Result -> if (state.outcome == SwapExecutionOutcome.COMPLETED) executedRate else rate
        }

        return Details(
            assets = assets,
            rate = displayedRate,
            route = route,
            fee = fee,
            recipient = recipient.takeIf { content is Content.Running },
            executionTime = executionTime.takeIf { content is Content.Running },
            exchangeId = exchangeId.takeIf { showExchangeId },
        )
    }

    private fun button(label: Int, action: Action): SwapExecutionButton = SwapExecutionButton(label = resourceManager.getString(label), action = action)

    private suspend fun formatOrderAmount(amount: BigDecimal, asset: AssetPayload): String {
        val symbol = chainRegistry.assetOrNull(asset.fullChainAssetId)?.symbol
        return tokenFormatter.formatToken(
            amount = amount,
            token = symbol ?: TokenSymbol(""),
            config = TokenConfig(useAbbreviation = false, includeAssetTicker = symbol != null),
        ).toString()
    }
}
