package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.SwapExecutionAnalytics
import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.AmountBucket
import io.novafoundation.nova.analytics.DurationBucket
import io.novafoundation.nova.analytics.SlippageBucket
import io.novafoundation.nova.analytics.SwapFailureReason
import io.novafoundation.nova.analytics.SwapRouteKind
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.validation.Validation
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_account_api.presenatation.navigation.ExtrinsicNavigationWrapper
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.NovaSwapCommission
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapStartPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.SlippageAlertMixin
import io.novafoundation.nova.feature_swap_impl.presentation.common.SlippageAlertMixinFactory
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeLoaderMixin
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapMaxActionProvider
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapMaxActionProviderFactory
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.verify
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SwapConfirmationPreparationTest {

    private val swapRouter = mock(SwapRouter::class.java)

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val walletUiUseCase = mock(WalletUiUseCase::class.java)

    private val slippageAlertMixinFactory = mock(SlippageAlertMixinFactory::class.java)

    private val addressIconGenerator = mock(AddressIconGenerator::class.java)

    private val validationExecutor = ValidationExecutor()

    private val tokenRepository = mock(TokenRepository::class.java)

    private val externalActions = mock(ExternalActions.Presentation::class.java)

    private val appLinksProvider = mock(AppLinksProvider::class.java)

    private val operationLoader = mock(SwapOperationLoader::class.java)

    private val operationMapper = mock(SwapOperationPayloadMapper::class.java)

    private val feeLoaderMixinFactory = mock(FeeLoaderMixinV2.Factory::class.java)

    private val swapFeeFormatter = mock(SwapFeeFormatter::class.java)

    private val descriptionBottomSheetLauncher = mock(DescriptionBottomSheetLauncher::class.java)

    private val arbitraryAssetUseCase = mock(ArbitraryAssetUseCase::class.java)

    private val maxActionProviderFactory = mock(SwapMaxActionProviderFactory::class.java)

    private val swapConfirmationDetailsFormatter = mock(SwapConfirmationDetailsFormatter::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val extrinsicNavigationWrapper = mock(ExtrinsicNavigationWrapper::class.java)

    private val analyticsService = mock(AnalyticsService::class.java)

    private val usdRateRepository = mock(UsdRateRepository::class.java)

    private val termsPreferences = mock(SwapTermsPreferences::class.java)

    private val executionInteractor = mock(SwapExecutionInteractor::class.java)

    private val quotePayload = mock(SwapQuotePayload::class.java)

    private val operation = SwapOperationPayload(
        metaAccountId = 7,
        quote = quotePayload,
        slippage = 0.01,
        fee = mock(SwapFeePayload::class.java),
        returnToTab = false,
    )

    private val quote = mock(SwapQuote::class.java)

    private val assetIn = asset(chainId = "chain-in", symbol = "IN", precision = 2)

    private val assetOut = asset(chainId = "chain-out", symbol = "OUT", precision = 3)

    private val chainIn = mock(Chain::class.java)

    private val chainOut = mock(Chain::class.java)

    private val fee = mock(SwapFee::class.java)

    private val validated = SwapPayload(fee = fee, swapQuote = quote, slippage = 2.percents, metaAccountId = 7)

    private val slippageAlertMixin = mock(SlippageAlertMixin::class.java)

    private val maxActionProvider = mock(SwapMaxActionProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private val feeMixin = mock(FeeLoaderMixinV2.Presentation::class.java) as SwapFeeLoaderMixin

    @Before
    fun setup() = runBlocking<Unit> {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        whenever(quotePayload.route).thenReturn(emptyList())
        val quotedPath = mock(QuotedPath::class.java) as QuotedPath<SwapGraphEdge>
        whenever(quotedPath.path).thenReturn(listOf(mock(QuotedEdge::class.java) as QuotedEdge<SwapGraphEdge>))
        whenever(quote.quotedPath).thenReturn(quotedPath)
        whenever(quote.hasExternalStep).thenReturn(true)
        whenever(quote.assetIn).thenReturn(assetIn)
        whenever(quote.assetOut).thenReturn(assetOut)
        whenever(quote.planksIn).thenReturn(BigInteger.valueOf(12_300))
        whenever(chainIn.name).thenReturn("Source network")
        whenever(chainOut.name).thenReturn("Destination network")
        whenever(chainRegistry.getChain("chain-in")).thenReturn(chainIn)
        whenever(chainRegistry.getChain("chain-out")).thenReturn(chainOut)
        whenever(usdRateRepository.getUsdRate(assetIn)).thenReturn(BigDecimal.valueOf(2))
        whenever(accountRepository.metaAccountFlow(7)).thenReturn(MutableSharedFlow())
        whenever(operationLoader.state(any())).thenReturn(MutableSharedFlow<SwapState>())
        whenever(operationLoader.loading).thenReturn(MutableStateFlow(false))
        whenever(walletUiUseCase.walletUiFlow(7)).thenReturn(MutableSharedFlow())
        whenever(slippageAlertMixinFactory.create(any(), any())).thenReturn(slippageAlertMixin)
        whenever(feeLoaderMixinFactory.create<SwapFee, FeeDisplay>(any(), any(), any(), any(), any())).thenReturn(feeMixin)
        whenever(maxActionProviderFactory.create(any(), any(), any(), any(), any(), any(), any())).thenReturn(maxActionProvider)
        whenever(maxActionProvider.maxAvailableBalance).thenReturn(MutableSharedFlow())
        whenever(resourceManager.getString(R.string.swap_nova_fee_disclaimer, NovaSwapCommission.FEE_PERCENT_DISPLAY)).thenReturn("Fee")
        whenever(resourceManager.getString(R.string.common_undefined_error_message)).thenReturn("Cannot execute swap")
        whenever(resourceManager.getString(R.string.swap_execution_interrupted)).thenReturn("Unknown transaction outcome")
        whenever(resourceManager.getString(R.string.common_transaction_submitted)).thenReturn("Submitted")
    }

    @After
    fun teardown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun `real provider warning is visible without a simulation notice`() = runTest {
        val warning = "The destination network is slow. Expect longer processing."
        prepareExternalReview(providerWarning = warning)

        withViewModel { viewModel ->
            assertEquals(warning, viewModel.warningMessage.first())
            verifyNoInteractions(executionInteractor, swapRouter)
        }
    }

    @Test
    fun `real review without a provider warning has no warning block`() = runTest {
        prepareExternalReview()

        withViewModel { viewModel ->
            assertNull(viewModel.warningMessage.first())
        }
    }

    @Test
    fun `direct simulation keeps its deposit notice alongside a provider warning`() = runTest {
        val warning = "Network delay"
        val notice = "No deposit will be sent."
        prepareExternalReview(providerWarning = warning, simulation = ChangeNowSimulation.WARNING)
        whenever(fee.segments).thenReturn(listOf(mock(SwapFee.SwapSegment::class.java)))
        whenever(resourceManager.getString(R.string.swap_simulation_direct_warning, "WARNING")).thenReturn(notice)

        withViewModel { viewModel ->
            assertEquals("$notice\n\n$warning", viewModel.warningMessage.first())
        }
    }

    @Test
    fun `mixed simulation keeps its notice when provider warning is absent`() = runTest {
        val notice = "The on-chain route is real. The ChangeNOW deposit is simulated."
        prepareExternalReview(simulation = ChangeNowSimulation.COMPLETED)
        whenever(fee.segments).thenReturn(List(2) { mock(SwapFee.SwapSegment::class.java) })
        whenever(resourceManager.getString(R.string.swap_simulation_mixed_warning, "COMPLETED")).thenReturn(notice)

        withViewModel { viewModel ->
            assertEquals(notice, viewModel.warningMessage.first())
        }
    }

    @Test
    fun `inline agreement can be checked and cleared without starting confirmation`() = runTest {
        prepareExternalReview()

        withViewModel { viewModel ->
            assertEquals(false, viewModel.terms.first()?.checked)
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            viewModel.confirmButtonClicked()
            runCurrent()

            viewModel.termsChecked(true)
            assertEquals(true, viewModel.terms.first()?.checked)
            assertEquals(ButtonState.NORMAL, viewModel.confirmButtonState.first())
            runCurrent()
            verifyNoInteractions(executionInteractor, swapRouter)
            verify(termsPreferences, never()).markAccepted(any())

            viewModel.termsChecked(false)
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            viewModel.confirmButtonClicked()
            runCurrent()

            verifyNoInteractions(executionInteractor, swapRouter)
            verify(termsPreferences, never()).markAccepted(any())
        }
    }

    @Test
    fun `reading terms on loaded external review leaves confirm disabled`() = runTest {
        prepareExternalReview()
        val termsUrl = "https://example.org/provider-terms"
        whenever(appLinksProvider.changeNowTermsUrl).thenReturn(termsUrl)

        withViewModel { viewModel ->
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            viewModel.termsClicked()
            viewModel.confirmButtonClicked()
            runCurrent()

            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            verify(externalActions).showBrowser(termsUrl)
            verifyNoInteractions(executionInteractor, swapRouter)
            verify(termsPreferences, never()).markAccepted(any())
        }
    }

    @Test
    fun `saved device agreement enables loaded review without checking again`() = runTest {
        prepareExternalReview()
        whenever(termsPreferences.isAccepted(SwapExchangeType.EXCHANGER_A)).thenReturn(true)

        withViewModel { viewModel ->
            assertNull(viewModel.terms.first())
            assertEquals(ButtonState.NORMAL, viewModel.confirmButtonState.first())

            verifyNoInteractions(executionInteractor, swapRouter)
            verify(termsPreferences, never()).markAccepted(any())
        }
    }

    @Test
    fun `a wallet change on an open review blocks confirmation even after agreement`() = runTest {
        val selection = prepareExternalReview()
        val otherWallet = mock(MetaAccount::class.java)
        whenever(otherWallet.id).thenReturn(8)
        whenever(resourceManager.getString(R.string.swap_review_wallet_changed)).thenReturn("Wallet changed")

        withViewModel { viewModel ->
            viewModel.termsChecked(true)
            assertEquals(ButtonState.NORMAL, viewModel.confirmButtonState.first())

            selection.value = otherWallet
            assertEquals("Wallet changed", viewModel.confirmationMessage.first { it != null })
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            assertEquals(7L, viewModel.recipientCard.first()?.wallet?.metaId)
            viewModel.confirmButtonClicked()
            runCurrent()

            verifyNoInteractions(executionInteractor, swapRouter)
        }
    }

    @Test
    fun `missing recipient blocks confirmation even with saved device agreement`() = runTest {
        prepareExternalReview(hasReceiveAddress = false)
        whenever(termsPreferences.isAccepted(SwapExchangeType.EXCHANGER_A)).thenReturn(true)
        whenever(resourceManager.getString(R.string.account_chain_not_found, "Destination network")).thenReturn("No account")

        withViewModel { viewModel ->
            assertEquals("No account", viewModel.confirmationMessage.first())
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            viewModel.confirmButtonClicked()
            runCurrent()

            verifyNoInteractions(executionInteractor, swapRouter)
        }
    }

    @Test
    fun `confirm opens execution only once after successful validation with consent`() = runTest {
        prepareExternalReview()
        val validation = preparePendingValidation()
        val opened = CompletableDeferred<SwapOperationPayload>()
        whenever(executionInteractor.requiresTracking(any())).thenReturn(true)
        whenever(operationMapper.toPayload(any(), eq(operation.metaAccountId), eq(operation.returnToTab))).thenReturn(operation)
        whenever(swapRouter.openSwapExecution(any())).thenAnswer {
            opened.complete(it.getArgument(0))
            Unit
        }

        withViewModel { viewModel ->
            viewModel.termsChecked(true)
            assertEquals(ButtonState.NORMAL, viewModel.confirmButtonState.first())
            viewModel.confirmButtonClicked()
            val payload = validation.started.await()
            assertEquals(ButtonState.PROGRESS, viewModel.confirmButtonState.first())
            assertEquals(false, viewModel.terms.first()?.enabled)
            viewModel.confirmButtonClicked()
            verifyNoInteractions(swapRouter)

            validation.proceed.complete(Unit)
            assertEquals(operation, opened.await())
            viewModel.confirmButtonClicked()
            runCurrent()

            verify(executionInteractor).validationSystem(operation.metaAccountId, emptySet())
            verify(executionInteractor).requiresTracking(payload)
            verify(swapRouter).openSwapExecution(operation)
            verifyNoMoreInteractions(swapRouter)
            verify(termsPreferences, never()).markAccepted(any())
        }
    }

    @Test
    fun `a wallet change during validation rejects the previously confirmed payload`() = runTest {
        val selection = prepareExternalReview()
        val validation = preparePendingValidation()
        val otherWallet = mock(MetaAccount::class.java)
        whenever(otherWallet.id).thenReturn(8)
        whenever(resourceManager.getString(R.string.swap_review_wallet_changed)).thenReturn("Wallet changed")

        withViewModel { viewModel ->
            viewModel.termsChecked(true)
            assertEquals(ButtonState.NORMAL, viewModel.confirmButtonState.first())
            viewModel.confirmButtonClicked()
            validation.started.await()
            selection.value = otherWallet
            assertEquals("Wallet changed", viewModel.confirmationMessage.first { it != null })

            validation.proceed.complete(Unit)
            viewModel.terms.first { it?.enabled == true }
            assertEquals(ButtonState.DISABLED, viewModel.confirmButtonState.first())
            verify(executionInteractor, never()).requiresTracking(any())
            verifyNoInteractions(swapRouter, operationMapper)
        }
    }

    @Test
    fun `domain failure emits the categorized failure once without navigation`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(
            SwapExecutionProgress.Result.Failed(error = IllegalStateException("Route changed"), stage = FailureStage.BEFORE_SUBMISSION)
        )
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            verify(analyticsService).track(
                argThat { event ->
                    val expected = AnalyticsEvent.SwapFailed(reason = SwapFailureReason.UNKNOWN, routeKind = SwapRouteKind.EXCHANGER)
                    event is AnalyticsEvent.SwapFailed && event.properties == expected.properties
                }
            )
            verifyNoMoreInteractions(analyticsService)
            verifyNoInteractions(swapRouter)
            assertEquals("Cannot execute swap", viewModel.errorLiveData.value?.getContentIfNotHandled())
        }
    }

    @Test
    fun `cancelled execution does not emit failure or navigate`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenThrowUnsafe(CancellationException())
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            verifyNoMoreInteractions(analyticsService)
            verifyNoInteractions(swapRouter)
            assertNull(viewModel.errorLiveData.value)
        }
    }

    @Test
    fun `cancelled signing leaves explicit retry available without reporting failure`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(
            SwapExecutionProgress.Result.Failed(error = SigningCancelledException(), stage = FailureStage.BEFORE_SUBMISSION)
        )
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            viewModel.startSwap(validated)
            runCurrent()
            verify(executionInteractor, times(2)).executeSingleSwap(validated)
            verify(analyticsService, times(2)).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            verifyNoMoreInteractions(analyticsService)
            verifyNoInteractions(swapRouter)
            assertNull(viewModel.errorLiveData.value)
        }
    }

    @Test
    fun `tracking opens once with the exact validated snapshot without starting execution`() = runTest {
        whenever(executionInteractor.requiresTracking(validated)).thenReturn(true)
        whenever(operationMapper.toPayload(any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(operation)
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            viewModel.startSwap(validated)
            runCurrent()
            val order = inOrder(analyticsService, swapRouter)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            order.verify(swapRouter).openSwapExecution(operation)
            val returnToTab = operation.returnToTab
            verify(operationMapper).toPayload(
                argThat { it.quote === quote && it.fee === fee && it.slippage == validated.slippage && it.dustCheckFee == validated.dustCheckFee },
                org.mockito.ArgumentMatchers.eq(validated.metaAccountId),
                org.mockito.ArgumentMatchers.eq(returnToTab)
            )
            verify(executionInteractor, never()).executeSingleSwap(any())
            verifyNoMoreInteractions(analyticsService)
        }
    }

    @Test
    fun `continuing a swap does not report another confirmation`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenThrowUnsafe(CancellationException())
        val start = SwapStartPayload.Continue(swapId = "swap", orderAttemptId = "attempt", firstStep = 1, order = SwapStartPayload.Order.New)
        withViewModel(operation = operation.copy(start = start)) { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()

            verify(executionInteractor).executeSingleSwap(validated)
            verifyNoInteractions(analyticsService)
        }
    }

    @Test
    fun `completed single step finishes on confirm and cannot run twice`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(SwapExecutionProgress.Result.Completed)
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            viewModel.startSwap(validated)
            runCurrent()
            val order = inOrder(analyticsService, executionInteractor, swapRouter)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            order.verify(executionInteractor).executeSingleSwap(validated)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapCompleted && it.properties == completedEvent().properties })
            order.verify(swapRouter).finishSwap(returnToTab = false)
            verifyNoMoreInteractions(analyticsService)
            verify(swapRouter, never()).openSwapExecution(any())
            assertEquals("Submitted", viewModel.toastLiveData.value?.getContentIfNotHandled())
        }
    }

    @Test
    fun `delayed single step keeps its submission hierarchy`() = runTest {
        val hierarchy = mock(SubmissionHierarchy::class.java)
        val result = SwapSubmissionResult(submissionHierarchy = hierarchy)
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(SwapExecutionProgress.Result.Submitted(result = result))
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            val order = inOrder(analyticsService, extrinsicNavigationWrapper)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapCompleted && it.properties == completedEvent().properties })
            order.verify(extrinsicNavigationWrapper).startNavigation(eq<SubmissionHierarchy>(hierarchy), any())
            verifyNoMoreInteractions(analyticsService)
            verifyNoInteractions(swapRouter)
            assertEquals("Submitted", viewModel.toastLiveData.value?.getContentIfNotHandled())
        }
    }

    @Test
    fun `unknown outcome blocks another confirm and reports interruption`() = runTest {
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(
            SwapExecutionProgress.Result.Failed(error = java.io.IOException("RPC response lost"), stage = FailureStage.UNKNOWN)
        )
        withViewModel { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            viewModel.startSwap(validated)
            runCurrent()
            verify(executionInteractor).executeSingleSwap(validated)
            verifyNoInteractions(swapRouter)
            assertEquals("Unknown transaction outcome", viewModel.errorLiveData.value?.getContentIfNotHandled())
        }
    }

    @Test
    fun `confirmation waits for USD lookup before executing or navigating`() = runTest {
        val rate = CompletableDeferred<BigDecimal?>()
        val deferredUsdRateRepository = DeferredUsdRateRepository(rate = rate)
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(SwapExecutionProgress.Result.Completed)

        withViewModel(usdRateRepository = deferredUsdRateRepository) { viewModel ->
            viewModel.startSwap(validated)
            runCurrent()
            verifyNoInteractions(analyticsService, executionInteractor, swapRouter)

            rate.complete(BigDecimal.valueOf(2))
            runCurrent()

            val order = inOrder(analyticsService, executionInteractor, swapRouter)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapConfirmed && it.properties == confirmedEvent().properties })
            order.verify(executionInteractor).executeSingleSwap(validated)
            order.verify(analyticsService).track(argThat { it is AnalyticsEvent.SwapCompleted && it.properties == completedEvent().properties })
            order.verify(swapRouter).finishSwap(returnToTab = false)
        }
    }

    @Test
    fun `USD lookup failure does not block execution or navigation`() = runTest {
        whenever(usdRateRepository.getUsdRate(assetIn)).thenThrowUnsafe(IOException("Rate lookup failed"))
        whenever(executionInteractor.executeSingleSwap(validated)).thenReturn(SwapExecutionProgress.Result.Completed)

        mockStatic(Log::class.java).use {
            withViewModel { viewModel ->
                viewModel.startSwap(validated)
                runCurrent()

                verify(executionInteractor).executeSingleSwap(validated)
                verify(swapRouter).finishSwap(returnToTab = false)
                verify(analyticsService, never()).track(argThat { it is AnalyticsEvent.SwapFailed })
                assertNull(viewModel.errorLiveData.value)
            }
        }
    }

    private fun preparePendingValidation(): PendingValidation {
        val validation = PendingValidation()
        val validationSystem = ValidationSystem(validation = validation)
        whenever(executionInteractor.validationSystem(operation.metaAccountId, emptySet())).thenReturn(validationSystem)
        return validation
    }

    private suspend fun prepareExternalReview(
        hasReceiveAddress: Boolean = true,
        providerWarning: String? = null,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    ): MutableStateFlow<MetaAccount> {
        val wallet = mock(MetaAccount::class.java)
        val walletModel = WalletModel(metaId = 7, name = "Review wallet", icon = null)
        val edge = mock(SwapGraphEdge::class.java)
        val token = mock(Token::class.java)
        val balance = mock(Asset::class.java)
        val amountIn = BigInteger.valueOf(12_300)
        val amountOut = BigInteger.valueOf(25_000)
        val direction = SwapDirection.SPECIFIED_IN
        val path = QuotedPath(
            direction = direction,
            path = listOf(
                QuotedEdge(
                    quotedAmount = amountIn,
                    quote = amountOut,
                    edge = edge,
                    providerWarning = providerWarning,
                    simulation = simulation,
                )
            ),
            roughFeeEstimation = PathRoughFeeEstimation.zero(),
            netAmountOut = amountOut,
            requestedAmount = amountIn,
        )
        val externalQuote = SwapQuote(
            amountIn = ChainAssetWithAmount(chainAsset = assetIn, amount = amountIn),
            amountOut = ChainAssetWithAmount(chainAsset = assetOut, amount = amountOut),
            priceImpact = Fraction.ZERO,
            quotedPath = path,
            executionEstimate = null,
            direction = direction,
            requestedAmount = amountIn,
        )
        val state = SwapState(quote = externalQuote, fee = fee, slippage = 2.percents)
        whenever(wallet.id).thenReturn(7)
        if (hasReceiveAddress) {
            whenever(wallet.accountIdIn(chainOut)).thenReturn(ByteArray(32) { it.toByte() })
        }
        val selection = MutableStateFlow(wallet)
        whenever(chainOut.addressPrefix).thenReturn(42)
        whenever(edge.exchangeType).thenReturn(SwapExchangeType.EXCHANGER_A)
        whenever(edge.restrictionKind).thenReturn(MutableStateFlow(SwapRestrictionKind.NONE))
        whenever(tokenRepository.getToken(any())).thenReturn(token)
        whenever(arbitraryAssetUseCase.assetFlow(eq(7L), any())).thenReturn(flowOf(balance))
        whenever(accountRepository.metaAccountFlow(7)).thenReturn(MutableStateFlow(wallet))
        whenever(accountRepository.selectedMetaAccountFlow()).thenReturn(selection)
        whenever(walletUiUseCase.walletUiFor(wallet)).thenReturn(walletModel)
        whenever(resourceManager.getString(R.string.swap_receive_on_network, "Destination network")).thenReturn("Receive on Destination network")
        whenever(operationLoader.state(any())).thenReturn(MutableStateFlow(state))
        return selection
    }

    private fun confirmedEvent() = AnalyticsEvent.SwapConfirmed(
        amountBucket = AmountBucket.FROM_100_TO_1K,
        slippageBucket = SlippageBucket.HIGH,
        assetIn = "IN",
        assetOut = "OUT",
        networkIn = "Source network",
        networkOut = "Destination network",
        routeKind = SwapRouteKind.EXCHANGER,
    )

    private fun completedEvent() = AnalyticsEvent.SwapCompleted(
        amountBucket = AmountBucket.FROM_100_TO_1K,
        durationBucket = DurationBucket.UNDER_5S,
        assetIn = "IN",
        assetOut = "OUT",
        networkIn = "Source network",
        networkOut = "Destination network",
        routeKind = SwapRouteKind.EXCHANGER,
    )

    private suspend fun TestScope.withViewModel(
        usdRateRepository: UsdRateRepository = this@SwapConfirmationPreparationTest.usdRateRepository,
        operation: SwapOperationPayload = this@SwapConfirmationPreparationTest.operation,
        test: suspend (SwapConfirmationViewModel) -> Unit,
    ) {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val executionAnalytics = SwapExecutionAnalytics(
            analyticsService = analyticsService,
            usdRateRepository = usdRateRepository,
            chainRegistry = chainRegistry,
        )
        val viewModel = SwapConfirmationViewModel(
            swapRouter = swapRouter,
            swapInteractor = swapInteractor,
            accountRepository = accountRepository,
            chainRegistry = chainRegistry,
            walletUiUseCase = walletUiUseCase,
            slippageAlertMixinFactory = slippageAlertMixinFactory,
            addressIconGenerator = addressIconGenerator,
            validationExecutor = validationExecutor,
            tokenRepository = tokenRepository,
            externalActions = externalActions,
            appLinksProvider = appLinksProvider,
            operationLoader = operationLoader,
            operationMapper = operationMapper,
            feeLoaderMixinFactory = feeLoaderMixinFactory,
            swapFeeFormatter = swapFeeFormatter,
            descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
            arbitraryAssetUseCase = arbitraryAssetUseCase,
            maxActionProviderFactory = maxActionProviderFactory,
            swapConfirmationDetailsFormatter = swapConfirmationDetailsFormatter,
            resourceManager = resourceManager,
            extrinsicNavigationWrapper = extrinsicNavigationWrapper,
            executionAnalytics = executionAnalytics,
            termsPreferences = termsPreferences,
            executionInteractor = executionInteractor,
            operationPayload = operation,
        )
        try {
            test(viewModel)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    private fun asset(chainId: String, symbol: String, precision: Int) = Chain.Asset(
        icon = null,
        id = 0,
        priceId = null,
        chainId = chainId,
        symbol = TokenSymbol(symbol),
        precision = precision.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = symbol,
    )

    private class PendingValidation : Validation<SwapPayload, SwapValidationFailure> {

        val started = CompletableDeferred<SwapPayload>()

        val proceed = CompletableDeferred<Unit>()

        override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> {
            started.complete(value)
            proceed.await()
            return ValidationStatus.Valid()
        }
    }

    private class DeferredUsdRateRepository(private val rate: CompletableDeferred<BigDecimal?>) : UsdRateRepository {

        override suspend fun getUsdRate(chainAsset: Chain.Asset): BigDecimal? = rate.await()
    }
}
