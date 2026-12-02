package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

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
import io.novafoundation.nova.feature_swap_impl.domain.swap.includesNovaFee
import io.novafoundation.nova.feature_swap_impl.domain.swap.swapRateDescriptionMode
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationPayload
import io.novafoundation.nova.feature_swap_impl.domain.validation.toSwapState
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.SlippageAlertMixinFactory
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.toSwapFailureReason
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.createForSwap
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.feature_swap_impl.presentation.main.mapSwapValidationFailureToUI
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
) : BaseViewModel(),
    Retriable by operationLoader,
    ExternalActions by externalActions,
    Validatable by validationExecutor,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    ExtrinsicNavigationWrapper by extrinsicNavigationWrapper {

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

    private var confirmedAt: Long? = null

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

    private val validationInProgress = combine(_validationInProgress, updatingQuote) { validating, updating -> validating || updating }

    private val agreedForReview = MutableStateFlow(false)

    internal val showTermsEvent = MutableLiveData<Event<Unit>>()

    val confirmButtonState = combine(operationLoader.loading, confirmationStateFlow, validationInProgress, agreedForReview) { loading, state, busy, agreed ->
        state.swapQuote.confirmationAction(agreed, termsPreferences).buttonState(loading, busy)
    }

    val swapDetails = confirmationStateFlow.map {
        swapConfirmationDetailsFormatter.format(it.swapQuote, slippageFlow.first())
    }

    val showNovaFeeDisclaimer: Flow<Boolean> = confirmationStateFlow.map {
        !it.swapQuote.hasExternalStep && it.swapQuote.includesNovaFee()
    }
        .distinctUntilChanged()
        .shareInBackground()

    val novaFeeDisclaimerText: String = resourceManager.getString(
        R.string.swap_nova_fee_disclaimer,
        NovaSwapCommission.FEE_PERCENT_DISPLAY
    )

    val wallet: Flow<WalletModel> = walletUiUseCase.walletUiFlow(operationPayload.metaAccountId)

    internal val recipient: Flow<SwapReviewRecipientModel> = combine(confirmationStateFlow, metaAccountFlow) { state, wallet ->
        state.swapQuote.reviewRecipient(wallet, chainRegistry)
    }.distinctUntilChanged()

    val addressFlow: Flow<AddressModel> = combine(chainIn, metaAccountFlow) { chainId, metaAccount ->
        addressIconGenerator.createAccountAddressModel(chainId, metaAccount)
    }

    init {
        initConfirmationState()

        handleMaxClick()
    }

    fun backClicked() {
        swapRouter.back()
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
        val description = if (quote.hasExternalStep) R.string.swap_external_slippage_description else R.string.swap_slippage_description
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
        val action = quote.confirmationAction(agreedForReview.value, termsPreferences)
        if (action.buttonState(operationLoader.loading.value, _validationInProgress.value || updatingQuote.value) != ButtonState.NORMAL) return

        when (action) {
            SwapConfirmationAction.SHOW_TERMS -> showTermsEvent.sendEvent()
            SwapConfirmationAction.EXECUTE -> validateAndExecuteSwap()
            SwapConfirmationAction.UNAVAILABLE -> Unit
        }
    }

    internal fun termsAccepted() {
        agreedForReview.value = true
        val quote = confirmationStateFlow.replayCache.lastOrNull()?.swapQuote ?: return
        if (quote.hasExternalStep) confirmButtonClicked()
    }

    private fun validateAndExecuteSwap() {
        _validationInProgress.value = true
        confirmedAt = System.currentTimeMillis()

        launch {
            val validationSystem = swapInteractor.validationSystem(operationPayload.metaAccountId)
            val payload = getValidationPayload()

            validationExecutor.requireValid(
                validationSystem = validationSystem,
                payload = payload,
                progressConsumer = _validationInProgress.progressConsumer(),
                validationFailureTransformerCustom = ::formatValidationFailure,
                block = ::executeSwap
            )
        }
    }

    /** Set once the user confirms; leaving the screen before that is an abandoned swap. */
    @Volatile
    private var confirmed = false

    override fun onCleared() {
        if (!confirmed) {
            analyticsService.track(AnalyticsEvent.SwapAbandoned(SwapStage.CONFIRM))
        }

        super.onCleared()
    }

    private suspend fun currentOperationPayload(): SwapOperationPayload {
        return operationMapper.toPayload(getValidationPayload().toSwapState(), operationPayload.metaAccountId, operationPayload.returnToTab)
    }

    private fun executeSwap(validPayload: SwapValidationPayload) = launchUnit {
        confirmed = true

        trackSwapConfirmed()

        if (swapInteractor.isDeepSwapAvailable(operationPayload.metaAccountId)) {
            swapRouter.openSwapExecution(
                operationMapper.toPayload(validPayload.toSwapState(), operationPayload.metaAccountId, operationPayload.returnToTab)
            )
        } else {
            executeFirstSwapStep(validPayload.fee)
        }
    }

    private suspend fun executeFirstSwapStep(fee: SwapFee) {
        swapInteractor.submitFirstSwapStep(fee)
            .onSuccess {
                _validationInProgress.value = false

                trackSwapCompleted()

                this.showToast(resourceManager.getString(R.string.common_transaction_submitted))

                startNavigation(it.submissionHierarchy) {
                    swapRouter.finishSwap(returnToTab = operationPayload.returnToTab)
                }
            }.onFailure {
                _validationInProgress.value = false

                analyticsService.track(AnalyticsEvent.SwapFailed(it.toSwapFailureReason()))

                showFirstSwapStepFailure(it)
            }
    }

    private fun trackSwapConfirmed() = launchUnit {
        val quote = confirmationStateFlow.first().swapQuote

        // fiat estimation is honestly unavailable without a token rate - skip the event in that case
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)

        analyticsService.track(
            AnalyticsEvent.SwapConfirmed(
                amountBucket = AmountBucket.fromOrUnknown(usdAmount),
                slippageBucket = SlippageBucket.from(slippageFlow.first().inPercents),
                assetIn = quote.assetIn.symbol.value,
                assetOut = quote.assetOut.symbol.value,
                networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
                networkOut = chainRegistry.getChain(quote.assetOut.chainId).name
            )
        )
    }

    private fun trackSwapCompleted() = launchUnit {
        val confirmedAt = confirmedAt ?: return@launchUnit
        val quote = confirmationStateFlow.first().swapQuote

        // fiat estimation is honestly unavailable without a token rate - skip the event in that case
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)

        analyticsService.track(
            AnalyticsEvent.SwapCompleted(
                amountBucket = AmountBucket.fromOrUnknown(usdAmount),
                durationBucket = DurationBucket.from(System.currentTimeMillis() - confirmedAt),
                assetIn = quote.assetIn.symbol.value,
                assetOut = quote.assetOut.symbol.value,
                networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
                networkOut = chainRegistry.getChain(quote.assetOut.chainId).name
            )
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

    private suspend fun getValidationPayload(): SwapValidationPayload {
        val confirmationState = confirmationStateFlow.first()
        val dustCheckFee = if (maxActionFlow.value == MaxAction.ACTIVE) {
            maxActionProvider.dustCheckFeeFor(confirmationState.swapQuote)
        } else {
            confirmationState.reviewedDustCheckFee
        }

        return SwapValidationPayload(
            swapQuote = confirmationState.swapQuote,
            fee = confirmationState.fee,
            slippage = slippageFlow.first(),
            metaAccountId = operationPayload.metaAccountId,
            dustCheckFee = dustCheckFee
        )
    }

    private fun formatValidationFailure(
        status: ValidationStatus.NotValid<SwapValidationFailure>,
        actions: ValidationFlowActions<SwapValidationPayload>
    ): TransformedFailure {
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
                showError(resourceManager.getString(R.string.common_undefined_error_message))
            }
            updatingQuote.value = false
        }
    }

    private fun initConfirmationState() {
        launch {
            val swapState = initialSwapState.first()

            val swapQuote = swapState.quote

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
