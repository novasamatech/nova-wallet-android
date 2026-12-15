package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.util.Log
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.LOG_TAG
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.analytics.SwapStage
import io.novafoundation.nova.analytics.AmountBucket
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.DurationBucket
import io.novafoundation.nova.analytics.SlippageBucket
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.address.AddressModel
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.base.errors.shouldIgnore
import io.novafoundation.nova.common.mixin.api.Validatable
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.combineToPair
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.sendEvent
import io.novafoundation.nova.common.utils.singleReplaySharedFlow
import io.novafoundation.nova.common.validation.TransformedFailure
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.validation.ValidationFlowActions
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.progressConsumer
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.presenatation.account.icon.createAccountAddressModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_account_api.presenatation.actions.showAddressActions
import io.novafoundation.nova.feature_account_api.presenatation.navigation.ExtrinsicNavigationWrapper
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.toExecuteArgs
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchPriceDifferenceDescription
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSlippageDescription
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_swap_api.domain.model.NovaSwapCommission
import io.novafoundation.nova.feature_swap_impl.domain.swap.swapRateDescriptionMode
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.toSwapState
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.SlippageAlertMixinFactory
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.toSwapFailureReason
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.trackSwapEvent
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.createForSwap
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.feature_swap_impl.presentation.main.mapSwapValidationFailureToUI
import io.novafoundation.nova.feature_swap_impl.presentation.main.recheckOnProceed
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapMaxActionProviderFactory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.feature_wallet_api.data.repository.planksToUsd

private data class SwapConfirmationState(
    val swapQuoteArgs: SwapQuoteArgs,
    val swapQuote: SwapQuote,
    val fee: SwapFee,
    val reviewedDustCheckFee: SwapDustCheckFee = SwapDustCheckFee.QuoteFee,
)

enum class MaxAction {
    ACTIVE,
    DISABLED
}

class SwapConfirmationViewModel(
    private val swapRouter: SwapRouter,
    private val swapInteractor: SwapInteractor,
    private val accountRepository: AccountRepository,
    private val chainRegistry: ChainRegistry,
    private val walletUiUseCase: WalletUiUseCase,
    private val slippageAlertMixinFactory: SlippageAlertMixinFactory,
    private val addressIconGenerator: AddressIconGenerator,
    private val validationExecutor: ValidationExecutor,
    private val tokenRepository: TokenRepository,
    private val externalActions: ExternalActions.Presentation,
    private val operationLoader: SwapOperationLoader,
    private val operationPayload: SwapOperationPayload,
    private val operationMapper: SwapOperationPayloadMapper,
    private val feeLoaderMixinFactory: FeeLoaderMixinV2.Factory,
    private val descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
    private val arbitraryAssetUseCase: ArbitraryAssetUseCase,
    private val maxActionProviderFactory: SwapMaxActionProviderFactory,
    private val swapConfirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
    private val resourceManager: ResourceManager,
    private val extrinsicNavigationWrapper: ExtrinsicNavigationWrapper,
    private val analyticsService: AnalyticsService,
    private val usdRateRepository: UsdRateRepository,
    private val termsPreferences: SwapTermsPreferences,
    private val executionInteractor: SwapExecutionInteractor,
) : BaseViewModel(),
    Retriable by operationLoader,
    ExternalActions by externalActions,
    Validatable by validationExecutor,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    ExtrinsicNavigationWrapper by extrinsicNavigationWrapper {

    private enum class ExecutionState { READY, STARTING, BLOCKED }

    private val swapFlowScope = viewModelScope

    private val confirmationStateFlow = singleReplaySharedFlow<SwapConfirmationState>()

    private val metaAccountFlow = accountRepository.metaAccountFlow(operationPayload.metaAccountId)
        .shareInBackground()

    private val slippageConfigFlow = confirmationStateFlow
        .mapNotNull { swapInteractor.slippageConfig(it.swapQuote.assetIn.chainId) }
        .shareInBackground()

    private val initialSwapState = operationLoader.state(viewModelScope).shareInBackground()

    private val slippageFlow = initialSwapState.map { it.slippage }
        .shareInBackground()

    val slippageAlertMixin = slippageAlertMixinFactory.create(slippageConfigFlow, slippageFlow)

    private val chainIn = initialSwapState.map {
        chainRegistry.getChain(it.quote.assetIn.chainId)
    }
        .shareInBackground()

    private val assetInFlow = initialSwapState.flatMapLatest {
        arbitraryAssetUseCase.assetFlow(operationPayload.metaAccountId, it.quote.assetIn)
    }
        .shareInBackground()

    private val assetOutFlow = initialSwapState.flatMapLatest {
        arbitraryAssetUseCase.assetFlow(operationPayload.metaAccountId, it.quote.assetOut)
    }
        .shareInBackground()

    private val maxActionFlow = MutableStateFlow(MaxAction.DISABLED)

    val feeMixin = feeLoaderMixinFactory.createForSwap(
        chainAssetIn = initialSwapState.map { it.quote.assetIn },
        interactor = swapInteractor
    )

    private val maxActionProvider = maxActionProviderFactory.create(
        scope = viewModelScope,
        assets = assetInFlow,
        outputAssets = confirmationStateFlow.map { it.swapQuote.assetOut },
        maxActive = maxActionFlow.map { it == MaxAction.ACTIVE },
        feeLoaderMixin = feeMixin,
    )

    private val _validationInProgress = MutableStateFlow(false)

    private val updatingQuote = MutableStateFlow(false)

    private var quoteUpdateJob: Job? = null

    private val executionState = MutableStateFlow(ExecutionState.READY)

    /** Set once the user confirms; leaving the screen before that is an abandoned swap. */
    @Volatile
    private var confirmed = false

    private val validationInProgress = combine(
        _validationInProgress,
        updatingQuote
    ) { validating, updating ->
        validating || updating
    }

    private val agreedForReview = MutableStateFlow(false)

    private val regionUnavailable = MutableStateFlow(false)

    internal val showTermsEvent = MutableLiveData<Event<Unit>>()

    val simulationMessage = confirmationStateFlow.map { state ->
        if (state.swapQuote.simulation == ChangeNowSimulation.DISABLED) {
            null
        } else {
            val message = if (state.fee.segments.size > 1) R.string.swap_simulation_mixed_warning else R.string.swap_simulation_direct_warning
            val notice = resourceManager.getString(message, state.swapQuote.simulation.name)
            val warning = state.swapQuote.quotedPath.path.last().providerWarning
            listOfNotNull(notice, warning).joinToString("\n\n")
        }
    }.distinctUntilChanged()

    val confirmationMessage = regionUnavailable.map { refused ->
        if (refused) resourceManager.getString(R.string.swap_region_unavailable) else null
    }.distinctUntilChanged()

    private val confirmationAction = combine(
        confirmationStateFlow,
        agreedForReview,
        regionUnavailable
    ) { state, agreed, refused ->
        state.swapQuote.confirmationAction(agreed, termsPreferences, regionUnavailable = refused)
    }

    val confirmButtonState = combine(
        operationLoader.loading,
        confirmationAction,
        validationInProgress,
        executionState
    ) { loading, action, busy, execution ->
        action.buttonState(loading = loading, busy = busy || execution == ExecutionState.STARTING, blocked = execution == ExecutionState.BLOCKED)
    }

    val swapDetails = confirmationStateFlow.map {
        swapConfirmationDetailsFormatter.format(it.swapQuote, slippageFlow.first())
    }

    val showNovaFeeDisclaimer: Flow<Boolean> = confirmationStateFlow.map {
        it.swapQuote.showNovaFeeDisclaimer()
    }
        .distinctUntilChanged()
        .shareInBackground()

    val novaFeeDisclaimerText: String = resourceManager.getString(
        R.string.swap_nova_fee_disclaimer,
        NovaSwapCommission.FEE_PERCENT_DISPLAY
    )

    val wallet: Flow<WalletModel> = walletUiUseCase.walletUiFlow(operationPayload.metaAccountId)

    internal val recipient: Flow<SwapReviewRecipientModel> = combine(
        confirmationStateFlow,
        metaAccountFlow
    ) { state, wallet ->
        state.swapQuote.reviewRecipient(wallet, chainRegistry)
    }.distinctUntilChanged()

    val addressFlow: Flow<AddressModel> = combine(
        chainIn,
        metaAccountFlow
    ) { chainId, metaAccount ->
        addressIconGenerator.createAccountAddressModel(chainId, metaAccount)
    }

    init {
        initConfirmationState()

        handleMaxClick()
    }

    fun backClicked() {
        if (executionState.value != ExecutionState.STARTING) swapRouter.back()
    }

    fun rateClicked() = launchUnit {
        val quote = confirmationStateFlow.first().swapQuote
        launchSwapRateDescription(resourceManager, quote.swapRateDescriptionMode())
    }

    fun priceDifferenceClicked() {
        launchPriceDifferenceDescription(resourceManager)
    }

    fun slippageClicked() = launchUnit {
        val quote = confirmationStateFlow.first().swapQuote
        val description = quote.slippageDescriptionRes()
        launchSlippageDescription(resourceManager, description)
    }

    fun networkFeeClicked() = launchUnit {
        swapRouter.openSwapFee(currentOperationPayload())
    }

    fun routeClicked() = launchUnit {
        swapRouter.openSwapRoute(currentOperationPayload())
    }

    fun accountClicked() {
        launch {
            val chainIn = chainIn.first()
            val addressModel = addressFlow.first()

            externalActions.showAddressActions(addressModel.address, chainIn)
        }
    }

    fun confirmButtonClicked() {
        val quote = confirmationStateFlow.replayCache.lastOrNull()?.swapQuote ?: return
        val action = quote.confirmationAction(agreedForReview.value, termsPreferences, regionUnavailable = regionUnavailable.value)
        if (executionState.value != ExecutionState.READY) return
        val busy = _validationInProgress.value || updatingQuote.value
        if (action.buttonState(loading = operationLoader.loading.value, busy = busy) != ButtonState.NORMAL) return

        when (action) {
            SwapConfirmationAction.SHOW_TERMS -> showTermsEvent.sendEvent()
            SwapConfirmationAction.EXECUTE -> validateSwap()
            SwapConfirmationAction.UNAVAILABLE -> Unit
        }
    }

    internal fun termsAccepted() {
        agreedForReview.value = true
        confirmButtonClicked()
    }

    private fun validateSwap(acknowledged: Set<SwapValidationFailure> = emptySet()) {
        if (executionState.value != ExecutionState.READY || updatingQuote.value || _validationInProgress.value) return
        _validationInProgress.value = true

        launch {
            val validationSystem = executionInteractor.validationSystem(operationPayload.metaAccountId, acknowledged)
            val payload = getSwapPayload()

            validationExecutor.requireValid(
                validationSystem = validationSystem,
                payload = payload,
                progressConsumer = _validationInProgress.progressConsumer(),
                validationFailureTransformerCustom = { status, actions ->
                    val recheck = actions.recheckOnProceed {
                        if (confirmationStateFlow.replayCache.lastOrNull()?.swapQuote === payload.swapQuote) {
                            validateSwap(acknowledged + status.reason)
                        }
                    }
                    formatValidationFailure(status, recheck)
                },
                block = ::startSwap
            )
        }
    }

    override fun onCleared() {
        if (!confirmed) {
            analyticsService.track(AnalyticsEvent.SwapAbandoned(SwapStage.CONFIRM))
        }

        super.onCleared()
    }

    private suspend fun currentOperationPayload(): SwapOperationPayload {
        return operationMapper.toPayload(getSwapPayload().toSwapState(), operationPayload.metaAccountId, operationPayload.returnToTab)
    }

    internal fun startSwap(validPayload: SwapPayload) {
        if (!executionState.compareAndSet(ExecutionState.READY, ExecutionState.STARTING)) return
        launch {
            try {
                confirmed = true
                val confirmedAt = System.currentTimeMillis()
                trackSwapConfirmed(validPayload)
                if (executionInteractor.requiresTracking(validPayload)) {
                    val operation = operationMapper.toPayload(
                        state = validPayload.toSwapState(),
                        metaAccountId = validPayload.metaAccountId,
                        returnToTab = operationPayload.returnToTab
                    ).copy(start = operationPayload.start)
                    executionState.value = ExecutionState.BLOCKED
                    swapRouter.openSwapExecution(operation)
                } else {
                    when (val result = executionInteractor.executeSingleSwap(validPayload)) {
                        SwapExecutionProgress.Result.Completed -> {
                            executionState.value = ExecutionState.BLOCKED
                            trackSwapCompleted(validPayload.swapQuote, confirmedAt)
                            showToast(resourceManager.getString(R.string.common_transaction_submitted))
                            swapRouter.finishSwap(returnToTab = operationPayload.returnToTab)
                        }
                        is SwapExecutionProgress.Result.Submitted -> {
                            executionState.value = ExecutionState.BLOCKED
                            trackSwapCompleted(validPayload.swapQuote, confirmedAt)
                            showToast(resourceManager.getString(R.string.common_transaction_submitted))
                            startNavigation(result.result.submissionHierarchy) {
                                swapRouter.finishSwap(returnToTab = operationPayload.returnToTab)
                            }
                        }
                        is SwapExecutionProgress.Result.Failed -> {
                            if (result.stage != FailureStage.BEFORE_SUBMISSION) executionState.value = ExecutionState.BLOCKED
                            if (!shouldIgnore(result.error)) {
                                analyticsService.trackSwapEvent { AnalyticsEvent.SwapFailed(result.error.toSwapFailureReason()) }
                                when (result.stage) {
                                    FailureStage.BEFORE_SUBMISSION -> showFirstSwapStepFailure(result.error)
                                    FailureStage.REJECTED -> showError(resourceManager.getString(R.string.common_failed))
                                    FailureStage.DELIVERY_FAILED -> showError(resourceManager.getString(R.string.swap_history_delivery_failed))
                                    FailureStage.UNKNOWN -> showError(resourceManager.getString(R.string.swap_execution_interrupted))
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!shouldIgnore(error)) {
                    Log.e(LOG_TAG, "Failed to start confirmed swap", error)
                    analyticsService.trackSwapEvent { AnalyticsEvent.SwapFailed(error.toSwapFailureReason()) }
                    showError(resourceManager.getString(R.string.common_undefined_error_message))
                }
            } finally {
                executionState.compareAndSet(ExecutionState.STARTING, ExecutionState.READY)
                _validationInProgress.value = false
            }
        }
    }

    private suspend fun trackSwapConfirmed(payload: SwapPayload) = analyticsService.trackSwapEvent {
        val quote = payload.swapQuote
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)
        AnalyticsEvent.SwapConfirmed(
            amountBucket = AmountBucket.fromOrUnknown(usdAmount),
            slippageBucket = SlippageBucket.from(payload.slippage.inPercents),
            assetIn = quote.assetIn.symbol.value,
            assetOut = quote.assetOut.symbol.value,
            networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
            networkOut = chainRegistry.getChain(quote.assetOut.chainId).name
        )
    }

    private suspend fun trackSwapCompleted(quote: SwapQuote, confirmedAt: Long) = analyticsService.trackSwapEvent {
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)
        AnalyticsEvent.SwapCompleted(
            amountBucket = AmountBucket.fromOrUnknown(usdAmount),
            durationBucket = DurationBucket.from(System.currentTimeMillis() - confirmedAt),
            assetIn = quote.assetIn.symbol.value,
            assetOut = quote.assetOut.symbol.value,
            networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
            networkOut = chainRegistry.getChain(quote.assetOut.chainId).name
        )
    }

    private fun showFirstSwapStepFailure(error: Throwable) {
        if (error !is SwapOperationSubmissionException) {
            showError(resourceManager.getString(R.string.common_undefined_error_message))
            return
        }

        when (error) {
            is SwapOperationSubmissionException.SimulationFailed -> showError(
                title = resourceManager.getString(R.string.common_dry_run_failed_title),
                text = resourceManager.getText(R.string.common_dry_run_failed_message)
            )
        }
    }

    private suspend fun getSwapPayload(): SwapPayload {
        val confirmationState = confirmationStateFlow.first()
        val dustCheckFee = if (maxActionFlow.value == MaxAction.ACTIVE) {
            maxActionProvider.dustCheckFeeFor(confirmationState.swapQuote)
        } else {
            confirmationState.reviewedDustCheckFee
        }

        return SwapPayload(
            swapQuote = confirmationState.swapQuote,
            fee = confirmationState.fee,
            slippage = slippageFlow.first(),
            metaAccountId = operationPayload.metaAccountId,
            dustCheckFee = dustCheckFee
        )
    }

    private fun formatValidationFailure(
        status: ValidationStatus.NotValid<SwapValidationFailure>,
        actions: ValidationFlowActions<SwapPayload>
    ): TransformedFailure {
        if (status.reason == SwapValidationFailure.RegionUnavailable) {
            regionUnavailable.value = true
            return TransformedFailure.Handled
        }
        return mapSwapValidationFailureToUI(
            resourceManager,
            status,
            actions,
            amountInSwapMaxAction = ::setMaxAmountIn,
            amountOutSwapMinAction = { _, amount -> setMinAmountOut(amount) },
            amountInSetAction = { _, amount -> setAmountIn(amount) }
        )
    }

    private fun setMaxAmountIn() {
        maxActionFlow.value = MaxAction.ACTIVE
    }

    private fun setMinAmountOut(amount: Balance) = launchUnit {
        maxActionFlow.value = MaxAction.DISABLED

        val confirmationState = confirmationStateFlow.first()

        calculateQuote(
            confirmationState.swapQuoteArgs.copy(
                amount = amount,
                swapDirection = SwapDirection.SPECIFIED_OUT
            )
        )
    }

    private fun setAmountIn(amount: Balance) = launchUnit {
        maxActionFlow.value = MaxAction.DISABLED

        val confirmationState = confirmationStateFlow.first()

        calculateQuote(
            confirmationState.swapQuoteArgs.copy(
                amount = amount,
                swapDirection = SwapDirection.SPECIFIED_IN
            )
        )
    }

    private fun calculateQuote(newSwapQuoteArgs: SwapQuoteArgs) {
        if (regionUnavailable.value) return
        quoteUpdateJob?.cancel()
        updatingQuote.value = true
        quoteUpdateJob = launch {
            runCatching {
                val swapQuote = swapInteractor.quote(newSwapQuoteArgs, swapFlowScope).getOrThrow()
                val executeArgs = swapQuote.toExecuteArgs(
                    slippage = slippageFlow.first(),
                    firstSegmentFees = feeMixin.feePaymentCurrency(),
                    metaAccountId = operationPayload.metaAccountId
                )
                val fee = swapInteractor.estimateFee(executeArgs)
                coroutineContext.ensureActive()
                feeMixin.setFee(fee)
                confirmationStateFlow.emit(SwapConfirmationState(newSwapQuoteArgs, swapQuote, fee))
            }.onFailure { error ->
                if (error is CancellationException) throw error
                maxActionFlow.value = MaxAction.DISABLED
                if (error is SwapRegionUnavailableException) {
                    regionUnavailable.value = true
                } else {
                    showError(resourceManager.getString(R.string.common_undefined_error_message))
                }
            }
            updatingQuote.value = false
        }
    }

    private fun initConfirmationState() {
        launch {
            val swapState = initialSwapState.first()

            val swapQuote = swapState.quote
            if (swapQuote.isRegionRestricted()) {
                regionUnavailable.value = true
            }

            val assetIn = swapQuote.assetIn
            val assetOut = swapQuote.assetOut

            val quoteArgs = SwapQuoteArgs(
                tokenIn = tokenRepository.getToken(assetIn),
                tokenOut = tokenRepository.getToken(assetOut),
                amount = swapQuote.requestedAmount,
                swapDirection = swapQuote.direction,
                metaAccountId = operationPayload.metaAccountId,
                route = swapState.fee.route,
            )

            feeMixin.setFee(swapState.fee)

            val newState = SwapConfirmationState(quoteArgs, swapQuote, swapState.fee, swapState.dustCheckFee)
            confirmationStateFlow.emit(newState)
        }
    }

    private fun handleMaxClick() {
        val maximumInput = maxActionProvider.maxAvailableBalance.map { it.actualBalance }
        combineToPair(maxActionFlow, maximumInput)
            .distinctUntilChanged()
            .filter { (maxAction, _) -> maxAction == MaxAction.ACTIVE }
            .onEach { (_, amount) ->
                // The fee mixin can update Max before the corresponding quote has been published.
                quoteUpdateJob?.join()
                if (maxActionFlow.value != MaxAction.ACTIVE) return@onEach

                val quoteArgs = confirmationStateFlow.first().swapQuoteArgs
                // Max sets the pay amount, while a SPECIFIED_OUT quote stores the receive amount.
                if (quoteArgs.amount == amount && quoteArgs.swapDirection == SwapDirection.SPECIFIED_IN) return@onEach
                calculateQuote(
                    quoteArgs.copy(
                        amount = amount,
                        swapDirection = SwapDirection.SPECIFIED_IN
                    )
                )
            }
            .launchIn(viewModelScope)
    }
}
