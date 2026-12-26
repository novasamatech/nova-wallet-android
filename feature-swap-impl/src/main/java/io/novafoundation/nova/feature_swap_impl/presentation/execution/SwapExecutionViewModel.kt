package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.util.Log
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.api.Validatable
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_account_api.presenatation.actions.showAddressActions
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.quotedAmount
import io.novafoundation.nova.feature_swap_api.domain.model.swapDirection
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.toParcel
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.swapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.SwapExecutionAnalytics
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.toAnalyticsRouteKind
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toSwapPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Summary
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withFailure
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withRecovered
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.withTransaction
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_swap_impl.presentation.main.mapSwapValidationFailureToUI
import io.novafoundation.nova.feature_swap_impl.presentation.main.recheckOnProceed
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.getChainOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class SwapExecutionViewModel internal constructor(
    operationLoader: SwapOperationLoader,
    private val continuationLoader: SwapContinuationLoader,
    private val operationPayload: SwapOperationPayload,
    private val executionInteractor: SwapExecutionInteractor,
    private val progressFormatter: SwapExecutionProgressFormatter,
    private val validationExecutor: ValidationExecutor,
    private val copyValueMixin: CopyValueMixin,
    private val savedState: SwapExecutionSavedState,
    private val externalActions: ExternalActions.Presentation,
    termsFactory: SwapExecutionTerms.Factory,
    private val resourceManager: ResourceManager,
    private val router: SwapRouter,
    private val chainRegistry: ChainRegistry,
    private val descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
    private val executionAnalytics: SwapExecutionAnalytics,
) : BaseViewModel(),
    Retriable by operationLoader,
    ExternalActions by externalActions,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    Validatable by validationExecutor {

    private val screen = MutableStateFlow(progressFormatter.preparing(restoring = savedState.status != Status.NEW))

    internal val progress = screen.asStateFlow()

    val simulationMessage = progressFormatter.simulationMessage(operationPayload.quote.simulation)

    private val visible = screen.subscriptionCount.map { it > 0 }

    private var checkpoint = if (savedState.status == Status.NEW) savedState.copy(status = Status.RUNNING) else savedState

    private var failedOperation: AtomicSwapOperation? = null

    private var validating = false

    private var closing = false

    private val terms = termsFactory.create(
        viewModel = this,
        operationLoader = operationLoader,
        operationPayload = operationPayload,
        progress = progress
    )

    val feeMixin = terms.feeMixin

    val confirmationDetailsFlow = terms.detailsFlow

    internal val reviewedFeeStatus
        get() = terms.reviewedFeeStatus

    init {
        launch {
            if (savedState.status == Status.NEW) {
                startSwap(loadOperation())
            } else {
                collectProgress(executionInteractor.restoreProgress(operationPayload.metaAccountId, visible))
            }
        }
    }

    fun saveExecutionState(): SwapExecutionSavedState = checkpoint

    private suspend fun loadOperation(): SwapPayload = terms.state().toSwapPayload(operationPayload.metaAccountId)

    private suspend fun startSwap(payload: SwapPayload) {
        collectProgress(executionInteractor.startSwap(payload, visible))
    }

    private suspend fun collectProgress(updates: Flow<SwapExecutionProgress>) {
        try {
            updates.inBackground().collect { update ->
                screen.value = progressModel(update)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.e("Swaps", "Could not display execution progress", error)
            screen.value = progressFormatter.interrupted()
        }
    }

    private suspend fun progressModel(update: SwapExecutionProgress): SwapExecutionProgressModel {
        return when (update) {
            is SwapExecutionProgress.Transaction -> {
                checkpoint = checkpoint.withTransaction(update)
                progressFormatter.inProgress(update.step, terms.state())
            }
            is SwapExecutionProgress.TransactionFailed -> transactionFailed(update)
            SwapExecutionProgress.Result.Completed -> transactionCompleted()
            is SwapExecutionProgress.Result.Submitted -> error("Delayed submissions must finish on Confirm")
            is SwapExecutionProgress.Result.Failed -> {
                executionAnalytics.failed(update.error, operationPayload.quote.toAnalyticsRouteKind())
                progressFormatter.failed(update)
            }
            is SwapExecutionProgress.Deposit -> {
                loadOperation()
                progressFormatter.deposit(update)
            }
            is SwapExecutionProgress.OutsideLimits -> progressFormatter.outsideLimits(update, operationPayload)
            is SwapExecutionProgress.ReviewOrder -> progressFormatter.reviewOrder(update)
            is SwapExecutionProgress.Remaining -> progressFormatter.remaining(update)
            is SwapExecutionProgress.Order -> orderProgress(update)
            SwapExecutionProgress.OrderMissing -> progressFormatter.missing()
            SwapExecutionProgress.RestoreCheckpoint -> restoreProgress()
            is SwapExecutionProgress.Recovered -> {
                checkpoint = checkpoint.withRecovered(update)
                restoreProgress()
            }
        }
    }

    private suspend fun orderProgress(update: SwapExecutionProgress.Order): SwapExecutionProgressModel {
        val now = System.currentTimeMillis()
        // A mixed route can spend several minutes on-chain before the deposit even starts.
        val startedAt = checkpoint.depositStartedAt ?: now.also {
            checkpoint = checkpoint.copy(depositStartedAt = it)
        }
        return progressFormatter.order(update, operationPayload, startedAt, now)
    }

    private suspend fun transactionFailed(update: SwapExecutionProgress.TransactionFailed): SwapExecutionProgressModel {
        checkpoint = checkpoint.withFailure(update, progressFormatter.failureMessage(update))
        failedOperation = update.step.operation
        executionAnalytics.failed(update.failure.error, operationPayload.quote.toAnalyticsRouteKind())
        return progressFormatter.outcome(terms.state(), checkpoint)
    }

    private suspend fun transactionCompleted(): SwapExecutionProgressModel {
        checkpoint = checkpoint.copy(status = Status.COMPLETED, at = System.currentTimeMillis())
        val state = terms.state()
        executionAnalytics.completed(state.quote, savedState.at)
        return progressFormatter.outcome(state, checkpoint)
    }

    private suspend fun restoreProgress(): SwapExecutionProgressModel {
        val state = terms.state()
        if (checkpoint.status == Status.FAILED) {
            failedOperation = state.fee.segments[checkpoint.stepIndex].operation
        } else {
            failedOperation = null
        }
        return progressFormatter.outcome(state, checkpoint)
    }

    fun transactionClicked() = launchUnit {
        val hash = checkpoint.transactionHash ?: return@launchUnit
        val chainId = checkpoint.transactionChainId ?: return@launchUnit
        externalActions.showExternalActions(ExternalActions.Type.Extrinsic(hash), chainRegistry.getChain(chainId))
    }

    fun rateClicked() = launchUnit {
        val model = screen.value
        val mode = when (model.summary) {
            Summary.Hidden, is Summary.Remaining -> return@launchUnit
            Summary.Review -> terms.state().quote.swapRateDescriptionMode()
            is SwapExecutionProgressModel.Details -> when {
                model.summary.rate == null -> return@launchUnit
                model.header == SwapExecutionOutcome.COMPLETED -> SwapRateDescriptionMode.Default
                else -> SwapRateDescriptionMode.Floating(novaFeePercentDisplay = null)
            }
        }
        launchSwapRateDescription(resourceManager, mode)
    }

    fun networkFeeClicked() {
        router.openSwapFee(SwapBreakdownPayload.Operation(operationPayload))
    }

    fun routeClicked() {
        router.openSwapRoute(SwapBreakdownPayload.Operation(operationPayload))
    }

    fun externalTransactionClicked(hash: String) = launchUnit {
        val chain = chainRegistry.getChain(operationPayload.quote.route.last().assetIn.chainId)
        externalActions.showExternalActions(ExternalActions.Type.Extrinsic(hash), chain)
    }

    fun recipientClicked() = launchUnit {
        if (closing) return@launchUnit
        val address = screen.value.details?.recipient?.address ?: return@launchUnit
        val chain = chainRegistry.getChainOrNull(operationPayload.quote.assetOut.chainId)
        if (chain != null) externalActions.showAddressActions(address, chain) else copyValueMixin.copyValue(address)
    }

    fun partRouteClicked(route: SwapBreakdownPayload.History) {
        if (closing || screen.value.parts.none { it.breakdown == route }) return
        router.openSwapRoute(route)
    }

    fun partRowClicked(action: SwapHistoryDetailsModel.Action) = launchUnit {
        if (closing) return@launchUnit
        when (action) {
            is SwapHistoryDetailsModel.Action.CopyExchangeId -> copyValueMixin.copyValue(action.value)
            is SwapHistoryDetailsModel.Action.Info -> {
                launchDescriptionBottomSheet(resourceManager.getString(action.title), action.value)
            }
            is SwapHistoryDetailsModel.Action.External -> externalActions.showExternalActions(action.type, action.chain)
        }
    }

    internal fun actionClicked(action: Action) {
        val model = screen.value
        if (closing || validating) return
        if (action != model.primaryButton?.action && action != model.secondaryButton?.action) return

        when (action) {
            Action.Close -> doneClicked()
            is Action.ShowHistory -> {
                closing = true
                router.showSwapInHistory(action.id)
            }
            Action.ViewToken -> router.openAssetDetails(operationPayload.quote.assetOut)
            is Action.ContactSupport -> externalActions.showBrowser(action.url)
            Action.Retry -> retryClicked()
            is Action.RetryOrder -> router.openRetrySwap(action.params.toPayload(operationPayload.metaAccountId, operationPayload.slippage))
            Action.Confirm -> confirmAgain(model)
            is Action.ReviewRemaining -> reviewRemaining(action.id, model)
        }
    }

    private fun reviewRemaining(id: SwapHistoryItemId, pending: SwapExecutionProgressModel) {
        validating = true
        launch {
            try {
                val review = continuationLoader.load(id, viewModelScope)
                if (closing || screen.value !== pending) return@launch
                review.onSuccess { operation ->
                    closing = true
                    router.reviewRemainingSwap(operation.copy(returnToTab = operationPayload.returnToTab))
                }.onFailure {
                    showError(resourceManager.getString(R.string.swap_remaining_unavailable))
                }
            } finally {
                validating = false
            }
        }
    }

    private fun confirmAgain(pending: SwapExecutionProgressModel, acknowledged: Set<SwapValidationFailure> = emptySet()) {
        if (closing || validating || screen.value !== pending) return
        validating = true
        launch {
            try {
                val payload = loadOperation()
                validationExecutor.requireValid(
                    validationSystem = executionInteractor.validationSystem(payload.metaAccountId, acknowledged),
                    payload = payload,
                    validationFailureTransformerCustom = { status, actions ->
                        val recheck = actions.recheckOnProceed { confirmAgain(pending, acknowledged + status.reason) }
                        mapSwapValidationFailureToUI(
                            resourceManager = resourceManager,
                            status = status,
                            actions = recheck,
                            amountInSwapMaxAction = ::retryClicked,
                            amountOutSwapMinAction = { _, _ -> retryClicked() },
                            amountInSetAction = { _, _ -> retryClicked() }
                        )
                    }
                ) { validated ->
                    if (!closing && screen.value === pending) {
                        screen.value = progressFormatter.preparing()
                        launch { startSwap(validated) }
                    }
                }
            } finally {
                validating = false
            }
        }
    }

    private fun retryClicked() {
        val quote = operationPayload.quote
        val payload = SwapSettingsPayload.RepeatOperation(
            assetIn = failedOperation?.assetIn?.toAssetPayload() ?: quote.assetIn,
            assetOut = failedOperation?.assetOut?.toAssetPayload() ?: quote.assetOut,
            amount = failedOperation?.estimatedSwapLimit?.quotedAmount ?: quote.requestedAmount,
            direction = failedOperation?.estimatedSwapLimit?.swapDirection?.toParcel() ?: quote.direction,
            source = SwapEntryPoint.RETRY,
            metaAccountId = operationPayload.metaAccountId,
            slippage = operationPayload.slippage,
        )
        router.openRetrySwap(payload)
    }

    fun backClicked() {
        if (screen.value.canClose && !validating) doneClicked()
    }

    private fun doneClicked() {
        if (closing) return
        closing = true
        router.finishSwap(returnToTab = operationPayload.returnToTab)
    }
}
