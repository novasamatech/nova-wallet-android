package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.util.Log
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.mixin.api.Validatable
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toSwapPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.main.mapSwapValidationFailureToUI
import io.novafoundation.nova.feature_swap_impl.presentation.main.recheckOnProceed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction
import kotlinx.coroutines.flow.MutableStateFlow
import io.novafoundation.nova.common.utils.flowOf
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.trackSwapEvent
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Summary
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.analytics.AmountBucket
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.DurationBucket
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.data.network.runtime.binding.DispatchError
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.formatting.format
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.quotedAmount
import io.novafoundation.nova.feature_swap_api.domain.model.remainingTimeWhenExecuting
import io.novafoundation.nova.feature_swap_api.domain.model.swapDirection
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.toParcel
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.swapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.toSwapFailureReason
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.createForSwap
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.feature_wallet_api.data.repository.planksToUsd

class SwapExecutionViewModel internal constructor(
    private val operationLoader: SwapOperationLoader,
    private val continuationLoader: SwapContinuationLoader,
    private val operationPayload: SwapOperationPayload,
    private val executionInteractor: SwapExecutionInteractor,
    private val progressFormatter: SwapExecutionProgressFormatter,
    private val validationExecutor: ValidationExecutor,
    private val copyValueMixin: CopyValueMixin,
    private val savedState: SwapExecutionSavedState,
    private val externalActions: ExternalActions.Presentation,
    private val swapInteractor: SwapInteractor,
    private val resourceManager: ResourceManager,
    private val router: SwapRouter,
    private val chainRegistry: ChainRegistry,
    private val tokenFormatter: TokenFormatter,
    private val feeLoaderMixinFactory: FeeLoaderMixinV2.Factory,
    private val confirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
    private val descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
    private val analyticsService: AnalyticsService,
    private val usdRateRepository: UsdRateRepository,
) : BaseViewModel(),
    Retriable by operationLoader,
    ExternalActions by externalActions,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    Validatable by validationExecutor {

    private val screen = MutableStateFlow(progressFormatter.preparing())

    internal val progress = screen.asStateFlow()

    val simulationMessage = operationPayload.quote.simulation.takeUnless { it == ChangeNowSimulation.DISABLED }
        ?.let { resourceManager.getString(R.string.swap_simulation_tracking_notice, it.name) }

    private val visible = screen.subscriptionCount.map { it > 0 }

    private var checkpoint = if (savedState.status == Status.NEW) savedState.copy(status = Status.RUNNING) else savedState

    private var failedStep: SwapProgressStep? = null

    private var validating = false

    private var closing = false

    val feeMixin = feeLoaderMixinFactory.createForSwap(
        chainAssetIn = flowOf { chainRegistry.asset(operationPayload.quote.assetIn.fullChainAssetId) },
        interactor = swapInteractor
    )

    // The fee can finish loading while the operation summary is still hidden.
    internal val reviewedFeeStatus
        get() = feeMixin.fee.value.takeIf { screen.value.showReviewedTerms }

    // An already signed order can be tracked from storage even if its original route is no longer available.
    private val swapStateFlow by lazy {
        operationLoader.state(viewModelScope)
            .onEach { state -> launch { feeMixin.setFee(state.fee) } }
            .shareInBackground()
    }

    val confirmationDetailsFlow = progress.map { it.showReviewedTerms }
        .distinctUntilChanged()
        .filter { it }
        .map {
            val state = swapStateFlow.first()
            confirmationDetailsFormatter.format(state.quote, state.slippage)
        }
        .filter { screen.value.showReviewedTerms }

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

    private suspend fun loadOperation(): SwapPayload = swapStateFlow.first().toSwapPayload(operationPayload.metaAccountId)

    private suspend fun startSwap(payload: SwapPayload) {
        collectProgress(executionInteractor.startSwap(payload, visible))
    }

    private suspend fun collectProgress(updates: Flow<SwapExecutionProgress>) {
        try {
            updates.inBackground().collect { update ->
                screen.value = when (update) {
                    is SwapExecutionProgress.Transaction -> transactionProgress(update.progress)
                    SwapExecutionProgress.Result.Completed -> transactionProgress(SwapProgress.Done)
                    is SwapExecutionProgress.Result.Submitted -> error("Delayed submissions must finish on Confirm")
                    is SwapExecutionProgress.Result.Failed -> {
                        analyticsService.trackSwapEvent { AnalyticsEvent.SwapFailed(update.error.toSwapFailureReason()) }
                        progressFormatter.failed(update)
                    }
                    is SwapExecutionProgress.Deposit -> {
                        loadOperation()
                        progressFormatter.deposit(update)
                    }
                    is SwapExecutionProgress.OutsideLimits -> progressFormatter.outsideLimits(update, operationPayload)
                    is SwapExecutionProgress.ReviewOrder -> progressFormatter.reviewOrder(update)
                    is SwapExecutionProgress.Remaining -> progressFormatter.remaining(update)
                    is SwapExecutionProgress.Order -> progressFormatter.order(update, operationPayload, savedState.at)
                    SwapExecutionProgress.OrderMissing -> progressFormatter.missing()
                    SwapExecutionProgress.RestoreCheckpoint -> restoreProgress()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.e("Swaps", "Could not display execution progress", error)
            screen.value = progressFormatter.interrupted()
        }
    }

    private suspend fun transactionProgress(progress: SwapProgress): SwapExecutionProgressModel {
        updateCheckpoint(progress)
        if (progress is SwapProgress.Failure) failedStep = progress.attemptedStep
        trackSwapProgress(progress, savedState.at)
        return progressFormatter.onChain(progress.toUi(swapStateFlow.first()))
    }

    private suspend fun restoreProgress(): SwapExecutionProgressModel {
        val state = swapStateFlow.first()
        val model = when (savedState.status) {
            Status.COMPLETED -> createCompletedStatus()
            Status.FAILED, Status.DELIVERY_FAILED -> {
                val segment = state.fee.segments[savedState.stepIndex]
                val step = SwapProgressStep(
                    index = savedState.stepIndex,
                    displayData = segment.operation.constructDisplayData(segment.netFlow),
                    operation = segment.operation
                )
                failedStep = step
                SwapProgress.Failure(
                    error = IllegalStateException(savedState.reason),
                    attemptedStep = step,
                    transaction = savedTransaction()
                ).toUi(state)
            }
            Status.NEW, Status.RUNNING -> SwapProgressModel.Interrupted(
                reason = resourceManager.getString(R.string.swap_execution_interrupted),
                at = createAtLabel(),
                steps = stepModels(state, checkpoint.stepIndex, unknown = true)
            )
        }
        return progressFormatter.onChain(model)
    }

    private fun savedTransaction(): SwapSubmittedTransaction? {
        val hash = checkpoint.transactionHash ?: return null
        val chain = checkpoint.transactionChainId ?: return null
        return SwapSubmittedTransaction(chainId = chain, hash = hash, failedOnChain = checkpoint.transactionFailed)
    }

    fun transactionClicked() = launchUnit {
        val transaction = savedTransaction() ?: return@launchUnit
        externalActions.showExternalActions(ExternalActions.Type.Extrinsic(transaction.hash), chainRegistry.getChain(transaction.chainId))
    }

    fun rateClicked() = launchUnit {
        val mode = when (screen.value.summary) {
            Summary.Hidden -> return@launchUnit
            Summary.Review -> swapStateFlow.first().quote.swapRateDescriptionMode()
            is SwapExecutionProgressModel.Details -> SwapRateDescriptionMode.Floating(novaFeePercentDisplay = null)
        }
        launchSwapRateDescription(resourceManager, mode)
    }

    fun networkFeeClicked() {
        router.openSwapFee(operationPayload)
    }

    fun routeClicked() {
        router.openSwapRoute(operationPayload)
    }

    fun externalTransactionClicked(hash: String) = launchUnit {
        val chain = chainRegistry.getChain(operationPayload.quote.route.last().assetIn.chainId)
        externalActions.showExternalActions(ExternalActions.Type.Extrinsic(hash), chain)
    }

    fun copyExchangeId(id: String) = copyValueMixin.copyValue(id)

    internal fun actionClicked(action: Action) {
        val model = screen.value
        if (closing || validating) return
        if (action != model.primaryButton?.action && action != model.secondaryButton?.action) return

        when (action) {
            Action.Close -> doneClicked()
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
                    validationSystem = swapInteractor.validationSystem(payload.metaAccountId, acknowledged),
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
        val failedOperation = failedStep?.operation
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

    private suspend fun trackSwapProgress(progress: SwapProgress, executionStartedAt: Long) {
        when (progress) {
            is SwapProgress.Done -> trackSwapCompleted(executionStartedAt)
            is SwapProgress.Failure -> analyticsService.trackSwapEvent { AnalyticsEvent.SwapFailed(progress.error.toSwapFailureReason()) }
            is SwapProgress.StepStarted, is SwapProgress.TransactionTracked -> {}
        }
    }

    private suspend fun trackSwapCompleted(executionStartedAt: Long) = analyticsService.trackSwapEvent {
        val quote = swapStateFlow.first().quote
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)
        AnalyticsEvent.SwapCompleted(
            amountBucket = AmountBucket.fromOrUnknown(usdAmount),
            durationBucket = DurationBucket.from(System.currentTimeMillis() - executionStartedAt),
            assetIn = quote.assetIn.symbol.value,
            assetOut = quote.assetOut.symbol.value,
            networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
            networkOut = chainRegistry.getChain(quote.assetOut.chainId).name
        )
    }

    private suspend fun SwapProgress.toUi(swapState: SwapState): SwapProgressModel {
        return when (this) {
            is SwapProgress.Done -> createCompletedStatus()
            is SwapProgress.Failure -> toUi(swapState)
            is SwapProgress.StepStarted -> toUi(swapState)
            is SwapProgress.TransactionTracked -> SwapProgress.StepStarted(step).toUi(swapState)
        }
    }

    private suspend fun SwapProgress.StepStarted.toUi(swapState: SwapState): SwapProgressModel.InProgress {
        val stepDescription = step.displayData.formatStep()
        val remainingExecutionTime = swapState.quote.executionEstimate?.remainingTimeWhenExecuting(step.index)

        return SwapProgressModel.InProgress(
            stepDescription = stepDescription,
            remainingTime = remainingExecutionTime,
            operationsLabel = swapState.inProgressLabelForStep(step.index)
        )
    }

    private fun SwapState.inProgressLabelForStep(stepIndex: Int): String {
        val totalSteps = fee.segments.size
        val currentStepNumber = stepIndex + 1
        return resourceManager.getString(R.string.swap_execution_operations_progress, currentStepNumber, totalSteps)
    }

    private suspend fun createCompletedStatus(): SwapProgressModel.Completed {
        val totalSteps = swapStateFlow.first().fee.segments.size
        val stepsLabel = resourceManager.getQuantityString(R.plurals.swap_execution_operations_completed, totalSteps, totalSteps)

        return SwapProgressModel.Completed(at = createAtLabel(), operationsLabel = stepsLabel)
    }

    private fun createAtLabel(): String {
        return resourceManager.formatDateTime(checkpoint.at)
    }

    private suspend fun SwapProgress.Failure.toUi(state: SwapState): SwapProgressModel {
        val unknown = checkpoint.status == Status.RUNNING
        val steps = stepModels(state, attemptedStep.index, unknown)
        return if (unknown) {
            SwapProgressModel.Interrupted(reason = resourceManager.getString(R.string.swap_execution_interrupted), at = createAtLabel(), steps = steps)
        } else {
            SwapProgressModel.Failed(
                reason = checkpoint.reason ?: createSwapFailureMessage(),
                at = createAtLabel(),
                steps = steps,
                canRetry = checkpoint.status == Status.FAILED,
            )
        }
    }

    private suspend fun stepModels(state: SwapState, failedIndex: Int, unknown: Boolean): List<SwapProgressModel.Step> {
        return state.fee.segments.mapIndexed { index, segment ->
            SwapProgressModel.Step(
                label = segment.operation.constructDisplayData(segment.netFlow).formatStep(),
                status = when {
                    index < failedIndex -> SwapProgressModel.StepStatus.COMPLETED
                    index > failedIndex -> SwapProgressModel.StepStatus.PENDING
                    unknown -> SwapProgressModel.StepStatus.UNKNOWN
                    else -> SwapProgressModel.StepStatus.FAILED
                },
                hasTransaction = index == failedIndex && checkpoint.transactionHash != null
            )
        }
    }

    private suspend fun updateCheckpoint(progress: SwapProgress) {
        checkpoint = when (progress) {
            is SwapProgress.StepStarted -> SwapExecutionSavedState(status = Status.RUNNING, stepIndex = progress.step.index)
            is SwapProgress.TransactionTracked -> checkpoint.copy(
                transactionChainId = progress.transaction.chainId,
                transactionHash = progress.transaction.hash,
                transactionFailed = progress.transaction.failedOnChain
            )
            is SwapProgress.Done -> checkpoint.copy(status = Status.COMPLETED, at = System.currentTimeMillis())
            is SwapProgress.Failure -> checkpoint.copy(
                status = progress.checkpointStatus(),
                at = System.currentTimeMillis(),
                reason = progress.createSwapFailureMessage()
            )
        }
    }

    private suspend fun SwapProgress.Failure.createSwapFailureMessage(): String {
        val failedStepNumber = attemptedStep.index + 1
        val label = attemptedStep.displayData.formatStep(forFailureMessage = true)

        val genericErrorMessage = resourceManager.getString(
            R.string.swap_execution_failure,
            failedStepNumber.format(),
            label
        )

        val errorFormatted = formatThrowable()

        return if (errorFormatted != null) {
            "$genericErrorMessage: $errorFormatted"
        } else {
            genericErrorMessage
        }
    }

    private fun SwapProgress.Failure.formatThrowable(): String? {
        return when (val error = error) {
            is SwapOperationSubmissionException.SimulationFailed -> resourceManager.getString(R.string.swap_dry_run_failed_inline_message)
            is CrossChainDeliveryFailedException -> resourceManager.getString(R.string.swap_history_delivery_failed)

            // Surface on-chain dispatch errors as Pallet.ErrorName (e.g. XYK.MaxInRatioExceeded)
            // instead of dropping the reason entirely
            is DispatchError.Module -> error.toString()

            else -> null
        }
    }

    private suspend fun AtomicOperationDisplayData.formatStep(forFailureMessage: Boolean = false): String {
        return when (this) {
            is AtomicOperationDisplayData.Swap -> {
                val (chain, fromAsset) = chainRegistry.chainWithAsset(from.chainAssetId)
                val toAsset = chainRegistry.asset(to.chainAssetId)

                val label = if (forFailureMessage) R.string.swap_execution_failure_swap_label else R.string.swap_execution_progress_swap_label
                resourceManager.getString(
                    label,
                    tokenFormatter.formatToken(from.amount, fromAsset),
                    tokenFormatter.formatToken(to.amount, toAsset),
                    chain.name
                )
            }

            is AtomicOperationDisplayData.Transfer -> {
                val destination = chainRegistry.getChain(to.chainId)
                formatTransferStep(from, amount, destination.name, forFailureMessage)
            }

            is AtomicOperationDisplayData.Exchange -> formatTransferStep(from.chainAssetId, from.amount, providerName, forFailureMessage)
        }
    }

    private suspend fun formatTransferStep(from: FullChainAssetId, amount: Balance, destination: String, forFailureMessage: Boolean): String {
        val (chain, asset) = chainRegistry.chainWithAsset(from)
        val formattedAmount = tokenFormatter.formatToken(amount, asset)
        return if (forFailureMessage) {
            resourceManager.getString(R.string.swap_execution_failure_transfer_label, formattedAmount, chain.name, destination)
        } else {
            resourceManager.getString(R.string.swap_execution_progress_transfer_label, formattedAmount, destination)
        }
    }
}
